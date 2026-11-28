package org.jetbrains.plugins.scala.lang.psi.types.nonvalue

import org.jetbrains.plugins.scala.lang.psi.api.statements.params.TypeParamIdOwner
import org.jetbrains.plugins.scala.lang.psi.types.ConstraintSystem.SubstitutionBounds
import org.jetbrains.plugins.scala.lang.psi.types.api._
import org.jetbrains.plugins.scala.lang.psi.types.recursiveUpdate.AfterUpdate.{ProcessSubtypes, ReplaceWith}
import org.jetbrains.plugins.scala.lang.psi.types.recursiveUpdate.ScSubstitutor
import org.jetbrains.plugins.scala.lang.psi.types.{Compatibility, ConstraintSystem, ConstraintsResult, Context, ScAbstractType, ScType, ScTypeExt, ScalaTypeVisitor}
import org.jetbrains.plugins.scala.project.ProjectContext

import scala.annotation.tailrec

final case class ScTypePolymorphicType(
  internalType: ScType,
  typeParameters: Seq[TypeParameter],
  // TODO: a dirty hack parameter, created in order ScalaTypePresentation.typeText generates proper text
  //  for polymorphic type created from ScTypeLambdaTypeElementImpl
  //  probably a dedicated type is required for ScTypeLambdaTypeElementImpl
  //  (see test testdata/lang/resolveSemanticDb/source/i3976.scala
  isLambdaTypeElement: Boolean = false
) extends NonValueType {
  override implicit def projectContext: ProjectContext = internalType.projectContext

  def polymorphicTypeSubstitutor: ScSubstitutor = polymorphicTypeSubstitutor(upperBoundOfInvariant = false)

  /**
   * The instances of the type parameters: the upper bound of a type parameter, which occurs only contravariantly in
   * the internal type, and the lower bound otherwise.
   *
   * @param upperBoundOfInvariant whether a type parameter, which occurs non-variantly (invariantly, or both co- and
   *                              contravariantly), and which has an upper bound, but no lower one, is instantiated to
   *                              the upper bound, as the Scala 3 compiler does, e.g. `String` for `Z` in
   *                              `[Z <: String] F[Z]` with an invariant `F`, as for `f((s: String) => 1)` with
   *                              `def f[Z](g: Z => Int)(using Tc): F[Z]`, while `Nothing` for an unbounded one, e.g.
   *                              `Set.empty`, or for one, which only occurs covariantly, e.g. `List[Nothing]` for
   *                              `[Z <: String] List[Z]`
   */
  def polymorphicTypeSubstitutor(upperBoundOfInvariant: Boolean): ScSubstitutor =
    ScSubstitutor.bind(typeParameters) { tp =>
      var contraVariant = 0
      var coVariant     = 0
      var inVariant     = 0

      internalType.recursiveVarianceUpdate() {
        case (typez: ScType, v: Variance) =>
          val typeParamId = typez match {
            case t: TypeParameterType    => t.typeParamId
            case UndefinedType(t, _)     => t.typeParamId
            case ScAbstractType(t, _, _) => t.typeParamId
            case _                       => -1L
          }

          if (typeParamId > 0) {
            if (tp.typeParamId == typeParamId) {
              if (v == Contravariant)  contraVariant += 1
              else if (v == Invariant) inVariant += 1
              else                     coVariant += 1
            }
          }
          ProcessSubtypes
      }

      def isNonVariant = inVariant != 0 || (coVariant != 0 && contraVariant != 0)

      def hasOnlyUpperBound =
        tp.lowerType.isNothing && !tp.upperType.isAny && !hasRecursiveTypeParameters(tp.upperType)

      if (coVariant == 0 && inVariant == 0 && contraVariant != 0)
        tp.upperType.inferValueType
      else if (upperBoundOfInvariant && isNonVariant && hasOnlyUpperBound)
        tp.upperType.inferValueType
      else
        tp.lowerType.inferValueType
    }

  def abstractTypeSubstitutor: ScSubstitutor = {
    val bounds = approximatedBounds()

    ScSubstitutor.bind(typeParameters) { tp =>
      val (lowerType, upperType) = bounds(tp)
      ScAbstractType(tp, lowerType, upperType)
    }
  }

  /**
   * The bounds of the type parameters, in which the other type parameters are approximated by abstract types with
   * their bounds, approximated in turn, as dotty approximates a type variable by a wildcard with its bounds (see
   * `wildApprox` in dotty's `ProtoTypes`), e.g. the upper bound of `DSL` in `[Host >: Foo, DSL <: C[Host]]` is
   * `C[ScAbstractType(Host, Foo, Any)]`. A bound in a cycle, e.g. the F-bound `Ordered[A]` of `A <: Ordered[A]`, is
   * approximated by `Nothing` or `Any`.
   *
   * @param narrowed a bound of a type parameter narrowed by the constraints on it, given its approximated
   *                 declared bound and whether it is the lower one
   */
  private def approximatedBounds(
    narrowed: (TypeParameter, ScType, Boolean) => ScType = (_, bound, _) => bound
  ): TypeParameter => (ScType, ScType) = {
    val typeParamsById = typeParameters.map(tp => tp.typeParamId -> tp).toMap

    // `None`, if `tpe` refers to a type parameter, the bounds of which are being approximated, i.e. in a cycle
    def approximated(tpe: ScType, visited: Set[Long]): Option[ScType] =
      if (!hasRecursiveTypeParameters(tpe))             Option(tpe)
      else if (tpe.hasRecursiveTypeParameters(visited)) None
      else
        Option(tpe.updateRecursively {
          case tpt: TypeParameterType if typeParamsById.contains(tpt.typeParamId) =>
            val typeParam      = typeParamsById(tpt.typeParamId)
            val (lower, upper) = boundsOf(typeParam, visited + typeParam.typeParamId)
            ScAbstractType(typeParam, lower, upper)
        })

    def boundsOf(typeParam: TypeParameter, visited: Set[Long]): (ScType, ScType) = {
      def bound(isLower: Boolean): ScType = {
        val declared = if (isLower) typeParam.lowerType else typeParam.upperType

        approximated(declared, visited) match {
          case Some(approximation) => narrowed(typeParam, approximation, isLower)
          case None                => if (isLower) Nothing else Any
        }
      }

      (bound(isLower = true), bound(isLower = false))
    }

    typeParam => boundsOf(typeParam, Set(typeParam.typeParamId))
  }

  /**
    * See [[scala.tools.nsc.typechecker.Infer.Inferencer#protoTypeArgs]]
    *
    * @param constraints             the constraints on the type parameters, which are known in addition to those
    *                                from the expected type `pt`, e.g. from the arguments typed already
    * @param withTypeParameterBounds whether the expected type is disregarded, if the result type can't conform to it
    *                                within the bounds of the type parameters, which include the constraints of
    *                                the preceding argument clauses, as Scala 3 does (see `constrainResult` in
    *                                `Application.init` in dotty's `Applications`), not only if it can't conform to it
    *                                at all.
    */
  def argsProtoTypeSubst(
    pt:                      Option[ScType],
    constraints:             ConstraintSystem = ConstraintSystem.empty,
    withTypeParameterBounds: Boolean          = false
  )(implicit context: Context): ScSubstitutor = {
    val maybeTypeParts = internalType match {
      case ScMethodType(retTpe, params, _) => Option((retTpe, params.map(_.paramType)))
      case FunctionType(retTpe, params)    => Option((retTpe, params))
      case _                               => None
    }

    maybeTypeParts match {
      case Some((retTpe, paramTypes)) =>
        val subst = undefinedSubstitutor

        def isWithinTypeParameterBounds(cs: ConstraintSystem): Boolean =
          (cs + Compatibility.typeParameterBoundsConstraints(typeParameters))
            .substitutionBounds(canThrowSCE = true)
            .isDefined

        val retTpeConformance = pt match {
          case Some(tpe) =>
            subst(retTpe).isConservativelyCompatible(ScTypePolymorphicType.withContravariantAbstractsLowered(tpe)) match {
              case cs: ConstraintSystem if withTypeParameterBounds && !isWithinTypeParameterBounds(cs) =>
                ConstraintsResult.Left
              case conformance => conformance
            }
          case None => ConstraintSystem.empty
        }

        // the expected type is disregarded, if the result type doesn't conform to it
        val allConstraints: ConstraintsResult = retTpeConformance match {
          case cs: ConstraintSystem     => cs + constraints
          case _ if constraints.isEmpty => retTpeConformance
          case _                        => constraints
        }

        if (allConstraints.isLeft) abstractTypeSubstitutor
        else
          allConstraints.constraints.substitutionBounds(canThrowSCE = false) match {
            case Some(SubstitutionBounds(_, lowerMap, upperMap)) =>
              val bounds = approximatedBounds { (tp, original, lower) =>
                val combine: (ScType, ScType) => ScType = if (lower) _ lub _  else _ glb _
                val map                                 = if (lower) lowerMap else upperMap

                map.get(tp.typeParamId) match {
                  case Some(b) => combine(b, original)
                  case None    => original
                }
              }

              ScSubstitutor.bind(typeParameters) { tp =>
                val varianceInParams = paramTypes.foldLeft(Variance.Bivariant) {
                  case (acc, tpe) => acc & tp.varianceInType(tpe)
                }

                val (loBound, hiBound) = bounds(tp)
                val emptyLoBound       = loBound.equiv(Nothing)
                val emptyHiBound       = hiBound.equiv(Any)

                if (!emptyLoBound && varianceInParams.isContravariant)
                  loBound
                else if (!emptyHiBound && (varianceInParams.isPositive || !emptyLoBound && hiBound.conforms(loBound)))
                  hiBound
                else ScAbstractType(tp, loBound, hiBound)
              }
            case None => abstractTypeSubstitutor
          }
      case _ => throw new IllegalArgumentException("argProtoTypeSubst call on non-poly-method type")
    }
  }

  def undefinedSubstitutor: ScSubstitutor =
    ScSubstitutor.bind(typeParameters)(UndefinedType(_))

  def abstractOrLowerTypeSubstitutor(implicit context: Context): ScSubstitutor = {
    //approximation of logic from scala.tools.nsc.typechecker.Infer.Inferencer#exprTypeArgs#variance
    val forVarianceCheck = internalType match {
      case mt: ScMethodType if mt.isImplicit => mt.copy(result = Any)(using mt.elementScope)
      case _ => internalType
    }
    val bounds = approximatedBounds()

    ScSubstitutor.bind(typeParameters) { tp =>
      val (lowerType, upperType) = bounds(tp)
      lazy val abstractType      = ScAbstractType(tp, lowerType, upperType)

      // a bound, which refers to the other type parameters, only approximates the type parameter, so it doesn't
      // replace it, e.g. `M` in `def fallible[F[_], M >: Mode[F]](using M)` is approximated by `M >: Mode[F_]`
      if (lowerType.equiv(Nothing) || hasRecursiveTypeParameters(tp.lowerType)) abstractType
      else {
        val isContraVar = tp.varianceInType(forVarianceCheck).isContravariant

        if (!isContraVar)                                  lowerType
        else if (hasRecursiveTypeParameters(tp.upperType)) abstractType
        else                                               upperType
      }
    }
  }

  def typeParameterOrLowerSubstitutor(implicit context: Context): ScSubstitutor =
    ScSubstitutor.bind(typeParameters) { tp =>
      val lowerType: ScType = if (hasRecursiveTypeParameters(tp.lowerType)) Nothing else tp.lowerType

      if (lowerType.equiv(Nothing)) TypeParameterType(tp)
      else lowerType
    }

  private lazy val typeParamIds = typeParameters.map(_.typeParamId).toSet

  private def hasRecursiveTypeParameters(typez: ScType): Boolean = typez.hasRecursiveTypeParameters(typeParamIds)

  override def inferValueType: ValueType = inferValueType(upperBoundOfInvariant = false)

  /** @param upperBoundOfInvariant see [[polymorphicTypeSubstitutor]] */
  def inferValueType(upperBoundOfInvariant: Boolean): ValueType =
    polymorphicTypeSubstitutor(upperBoundOfInvariant)(internalType.inferValueType).asInstanceOf[ValueType]

  @tailrec
  override def equivInner(r: ScType, constraints: ConstraintSystem, falseUndef: Boolean)(implicit context: Context): ConstraintsResult = {
    var lastConstraints = constraints
    r match {
      case p: ScTypePolymorphicType =>
        if (typeParameters.length != p.typeParameters.length) return ConstraintsResult.Left
        val subst = ScSubstitutor.bind(typeParameters, p.typeParameters)(TypeParameterType(_))
        var i = 0
        while (i < typeParameters.length) {
          var t = subst(typeParameters(i).lowerType).equiv(p.typeParameters(i).lowerType, lastConstraints, falseUndef)
          if (t.isLeft) return ConstraintsResult.Left
          lastConstraints = t.constraints
          t = subst(typeParameters(i).upperType).equiv(p.typeParameters(i).upperType, lastConstraints, falseUndef)
          if (t.isLeft) return ConstraintsResult.Left
          lastConstraints = t.constraints
          i = i + 1
        }
        subst(internalType).equiv(p.internalType, lastConstraints, falseUndef)
      case _ =>
        r.typeConstructor match {
          case Some(tc) => equivInner(tc, constraints, falseUndef)
          case None     => ConstraintsResult.Left
        }
    }
  }

  override def visitType(visitor: ScalaTypeVisitor): Unit = visitor.visitTypePolymorphicType(this)

  override def typeDepth: Int = internalType.typeDepth.max(typeParameters.toArray.depth)
}

object ScTypePolymorphicType {
  def unapply(arg: ScTypePolymorphicType): Option[(ScType, Seq[TypeParameter])] =
    Some((arg.internalType, arg.typeParameters))

  /**
   * The abstract types in the expected type `pt` of an invocation are the type parameters of an enclosing invocation,
   * which are not determined yet. The compiler replaces them by wildcards (`Infer.protoTypeArgs`), so that they don't
   * restrict the type parameters of this invocation. In a contravariant position of `pt`, e.g. `R` in
   * `ZIO[Scope with R, E, A]`, they become part of a lower bound, where the constraint system approximates them by
   * their upper bounds, so they are approximated by their lower bounds beforehand, SCL-22614.
   * It is only used to derive the expected types of the arguments, the invocation itself is typed as before.
   * In the other positions, the constraint system already approximates them by the bounds that restrict the least.
   */
  def withContravariantAbstractsLowered(pt: ScType): ScType =
    pt.recursiveVarianceUpdate(Variance.Covariant) {
      case (ScAbstractType(_, lower, _), variance) if variance == Variance.Contravariant => ReplaceWith(lower)
      case _                                                                            => ProcessSubtypes
    }
}
