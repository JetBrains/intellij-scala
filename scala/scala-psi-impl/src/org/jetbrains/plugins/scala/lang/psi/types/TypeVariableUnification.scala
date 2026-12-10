package org.jetbrains.plugins.scala.lang.psi.types

import com.intellij.psi.{PsiClass, PsiTypeParameter}
import org.jetbrains.plugins.scala.extensions.PsiClassExt
import org.jetbrains.plugins.scala.lang.psi.api.statements.params.TypeParamIdOwner
import org.jetbrains.plugins.scala.lang.psi.types.ScalaConformance._
import org.jetbrains.plugins.scala.lang.psi.types.SmartSuperTypeUtil._
import org.jetbrains.plugins.scala.lang.psi.types.api.{ParameterizedType, TypeParameter, TypeParameterType, _}
import org.jetbrains.plugins.scala.lang.psi.types.nonvalue.ScTypePolymorphicType
import org.jetbrains.plugins.scala.lang.psi.types.recursiveUpdate.ScSubstitutor
import org.jetbrains.plugins.scala.project._

/**
  * Conformance parts related to HK type-variable unification
  * and related kind-checking infrastructure.
  */
trait TypeVariableUnification { self: ScalaConformance & ProjectContextOwner =>
  import TypeVariableUnification._



  /**
    * Performs subtyping check of the form:
    * {{{
    * TC1[T1,..., TN] <: TC2[T'1,...,T'K]
    * }}},
    * where at least one of (TC1, TC2) is a higher-kinded type variable
    * (i.e. parameterized type with [[org.jetbrains.plugins.scala.lang.psi.types.api.UndefinedType]] as its designator)
    */
  private def unifyTypeVariable(
    typeVariable: ParameterizedType,
    tpe:          ParameterizedType,
    constraints:  ConstraintSystem,
    boundKind:    Bound,
    visited:      Set[PsiClass],
    checkWeak:    Boolean
  )(implicit
    context: Context
  ): UnificationResult = {
    val (tvDes, tvArgs) = typeVariable match {
      case ParameterizedType(UndefinedType(tp, _), typeArgs) => (tp, typeArgs)
      case _ =>
        throw new IllegalArgumentException(s"Only higher-order type variables can be unified, actual: ${typeVariable.canonicalText}")
    }

    def addBound(constraints: ConstraintSystem, bound: ScType): ConstraintSystem =
      boundKind match {
        case Bound.Lower       => constraints.withLower(tvDes, bound)
        case Bound.Upper       => constraints.withUpper(tvDes, bound)
        case Bound.Equivalence => addParam(tvDes, bound, constraints)
      }

    val args = tpe.typeArguments
    val des  = tpe.designator

    val captureLength        = args.length - tvArgs.length
    val tpeTypeParameters    = TypeVariableUnification.extractTypeParameters(des)
    val abstractedTypeParams = tpeTypeParameters.drop(captureLength)
    val tvTypeParameters     = tvDes.typeParameters

    val (lhsArgs, rhsArgs, lhsTypeParams, rhsTypeParams) = boundKind match {
      case Bound.Upper => (args, tvArgs, tpeTypeParameters, tvTypeParameters)
      case _           => (tvArgs, args, tvTypeParameters, tpeTypeParameters)
    }

    // Scala 3 compares the arguments with the variances of the type constructor, which the type variable is bound to,
    // rather than with those of the type variable, e.g. `List[Int] <: F[A]` only gives `A >: Int`, since `List` is
    // covariant, see `compareAppliedTypeParamRef` in dotty's `TypeComparer`
    def argumentTypeParams(typeVariableParams: Seq[TypeParameter]): Seq[TypeParameter] =
      if (context.isScala3) abstractedTypeParams
      else                  typeVariableParams

    // Scala 3 keeps the bound of a type variable in its constraint, so a type constructor, which doesn't conform to
    // the bound, doesn't instantiate it, and the supertypes of `tpe` are tried instead, e.g. `S` of
    // `S[X] <: IterableOps[X, S, S[X]]` isn't instantiated to `Array` for `Array[Int] <: S[A]`, so that the argument
    // is converted (SCL-24986). Scala 2 instantiates it and reports the bound, see `checkBounds` in scalac's `Infer`.
    // As for the base types of a class type in `ScalaConformance`, the type constructor is checked by its class.
    def violatesUpperBound: Boolean =
      context.isScala3 && boundKind != Bound.Upper && (
        upperBoundClass(tvDes).exists { bound =>
          des.extractClass.exists(cls => cls != bound && !cls.isInheritor(bound, true))
        } || captureLength == 0 && violatesSelfReferentialBound
      )

    // A bound, which refers to the type variable itself, is checked with the type constructor in place of it, e.g. `S`
    // of `S[X] <: IterableOps[X, S, S[X]]` isn't instantiated to `ArraySeq.ofRef` for `ofRef[String] <: S[A]`, since
    // `ofRef[X] <: IterableOps[X, ofRef, ofRef[X]]` doesn't hold, as the `CC` of `ofRef` is `ArraySeq`, but to `ArraySeq`
    // by the supertypes of `ofRef[String]`, as in the compiler. Such a bound is a type lambda in terms of the type
    // parameters of the type variable, e.g. `[X] IterableOps[X, S, S[X]]`, see `extractBound` in `ScTypeParamImpl`.
    // So is an abstract type constructor, the supertypes of which are those of its bound, see `tryUnifyParent`.
    def violatesSelfReferentialBound: Boolean = tvDes.upperType match {
      case ScTypePolymorphicType(body, _) if body.hasRecursiveTypeParameters(Set(tvDes.typeParamId)) =>
        val instantiated = ScSubstitutor.bind(Seq(tvDes))(_ => des)(body)
        val applied      = ScParameterizedType(des, tvTypeParameters.map(TypeParameterType(_)))

        !applied.conforms(instantiated)
      case _ => false
    }

    if (!unifiableKinds(abstractedTypeParams, tvTypeParameters))
      UnificationResult.Failure
    else if (violatesUpperBound)
      UnificationResult.Failure
    else if (captureLength == 0) {
       /** Higher-kinded type var with the same arity as `tpe` */
      val unifiedConstraints = checkParameterizedType(
        argumentTypeParams(lhsTypeParams),
        lhsArgs,
        rhsArgs,
        addBound(constraints, des),
        visited,
        checkWeak,
        boundKind == Bound.Equivalence
      )

      UnificationResult.Success(unifiedConstraints)
    } else if (captureLength > 0 && projectContext.project.isPartialUnificationEnabled) {
      /** Partial unification */
      val (captured, abstracted) = rhsArgs.splitAt(captureLength)

      // The type parameters, which are inferred from the arguments of the type variable, e.g. `A` of `M[A]` for
      // `def meh[M[_ <: A], A](x: M[A])`, are undefined types in the bounds of its type parameters, e.g. `_ <: A`, so
      // that the bound `U <: X` of `class Foo[T, U <: X]` fits it for `meh(new Foo[Int, Y])` with `A = Y`, as in scalac
      // (t2712-4), rather than not, as `A` would be compared as a rigid type parameter
      val inferredTypeParams = tvArgs.flatMap { arg =>
        var typeParams = List.empty[TypeParameter]
        arg.visitRecursively {
          case UndefinedType(tp, _) => typeParams ::= tp
          case _                    => ()
        }
        typeParams
      }.distinctBy(_.typeParamId)

      val boundsFit =
        checkTypeConstructorParameterBounds(
          lhsTypeParams,
          rhsTypeParams.drop(captureLength),
          ScSubstitutor.bind(inferredTypeParams)(UndefinedType(_))
        )

      if (!boundsFit) {
        if (context.isScala3) return UnificationResult.Failure //this is a normal failure under scala 3, retry with super types
        else                  return UnificationResult.TypeParameterBoundViolated
      }

      val conformance =
        checkParameterizedType(
          argumentTypeParams(tvTypeParameters),
          lhsArgs,
          abstracted,
          constraints,
          visited,
          checkWeak,
          boundKind == Bound.Equivalence
        )

      if (conformance.isRight) {
        val abstractedTypeParams = abstracted.indices.map { idx =>
          val tvTp = tvTypeParameters(idx)
          TypeParameter.light("p" + idx + "$$", tvTp.typeParameters, tvTp.lowerType, tvTp.upperType)
        }

        val typeConstructor =
          ScTypePolymorphicType(
            ScParameterizedType(
              des,
              captured ++ abstractedTypeParams.map(TypeParameterType(_))
            ),
            abstractedTypeParams
          )

        val constraintsWithBound = addBound(conformance.constraints, typeConstructor)

        UnificationResult.Success(constraintsWithBound)
      } else UnificationResult.Success(conformance)
    } else UnificationResult.Failure
  }

  /**
   * @param undefine replaces the type parameters, which are inferred, in the bounds by undefined types
   */
  private def checkTypeConstructorParameterBounds(
    lhsTypeParams:        Seq[TypeParameter],
    abstractedTypeParams: Seq[TypeParameter],
    undefine:             ScSubstitutor
  ): Boolean = {
    lhsTypeParams.zip(abstractedTypeParams).forall { case (lhsTparam, abstractedTypeParam) =>
      undefine(lhsTparam.upperType).conforms(undefine(abstractedTypeParam.upperType)) &&
        undefine(abstractedTypeParam.lowerType).conforms(undefine(lhsTparam.lowerType))
    }
  }

  /**
    * Recursively walk through supertypes of `tpe` until one,
    * which `hkTpe` can be unified with is found. In case there is no
    * such supertype, or when trying to check if `hkTv` is a subtype of
    * `tpe` (i.e. `boundKind` == `Bound.Upper`) returns `ConstraintsResult.Left`.
    */
  private def tryUnifyParent(
    hkTv:        ParameterizedType,
    tpe:         ParameterizedType,
    constraints: ConstraintSystem,
    boundKind:   Bound,
    visited:     Set[PsiClass],
    checkWeak:   Boolean
  )(implicit
    context: Context
  ): ConstraintsResult = {
    import SmartSuperTypeUtil.TraverseSupers._

    var unificationConstraints: ConstraintsResult = ConstraintsResult.Left

    def traverse(tpe: ScType): ConstraintsResult = {
      traverseSuperTypes(tpe, (tp, _, _) =>
          tp match {
            case ptpe: ParameterizedType =>
              val tryUnify = unifyTypeVariable(hkTv, ptpe, constraints, boundKind, visited, checkWeak)
              tryUnify match {
                case UnificationResult.TypeParameterBoundViolated =>
                  unificationConstraints = ConstraintsResult.Left; Stop
                case UnificationResult.Failure => ProcessParents
                case UnificationResult.Success(unified) => unificationConstraints = unified; Stop
              }
            case _ => ProcessParents
          }
      )
      unificationConstraints
    }

    boundKind match {
      // The supertypes of an applied abstract type constructor are those of its bound, as in the base type sequence
      // in scalac and in `compareAppliedType1` in dotty's `TypeComparer`, e.g. `Iterable` of `CC[Option[A]]` for
      // `CC[X] <: SortedSet[X] with SortedSetOps[X, CC, CC[X]]`, which isn't an instance of `S[X] <: IterableOps[X, S, _]`
      // itself, while `Iterable` is (i3965). The type constructors, which are visited so, guard against cyclic bounds,
      // e.g. `F[X] <: G[X], G[X] <: F[X]`, which are illegal.
      case Bound.Lower =>
        appliedUpperBound(tpe) match {
          case Some((typeConstructor, _)) if visited.contains(typeConstructor) => ConstraintsResult.Left
          case Some((typeConstructor, upper: ParameterizedType)) =>
            unifyHK(hkTv, upper, constraints, boundKind, visited + typeConstructor, checkWeak)
          case Some((_, upper)) => traverse(upper)
          case None             => traverse(tpe)
        }
      case Bound.Upper | Bound.Equivalence => unificationConstraints
    }
  }

  /**
    * Tries to unify given higher-kinded type variable by
    * first unwrapping type aliases and then consecutively
    * going through `tpe` supertypes until unifiable type is found.
    */
  @scala.annotation.tailrec
  private[psi] final def unifyHK(
    hkTv:        ParameterizedType,
    tpe:         ParameterizedType,
    constraints: ConstraintSystem,
    boundKind:   Bound,
    visited:     Set[PsiClass],
    checkWeak:   Boolean
  )(implicit
    context: Context
  ): ConstraintsResult =
    unifyTypeVariable(hkTv, tpe, constraints, boundKind, visited, checkWeak) match {
      case UnificationResult.TypeParameterBoundViolated => ConstraintsResult.Left
      case UnificationResult.Failure =>
        tpe match {
          case AliasType(_, Right(lower: ParameterizedType), _, _) =>
            unifyHK(hkTv, lower, constraints, boundKind, visited, checkWeak)
          case _ => tryUnifyParent(hkTv, tpe, constraints, boundKind, visited, checkWeak)
        }
      case UnificationResult.Success(constraints) => constraints
    }
}

object TypeVariableUnification {

  /**
   * The class of the upper bound of the higher-kinded type variable `typeVariable`, unless it is `Any` or `Object`,
   * e.g. `IterableOps` for `S[X] <: IterableOps[X, S, S[X]]`, by which a type constructor is checked against the bound.
   * Such a bound is a type lambda, e.g. `[X] IterableOps[X, S, S[X]]`, see `extractBound` in `ScTypeParamImpl`.
   */
  def upperBoundClass(typeVariable: TypeParameter)(implicit context: Context): Option[PsiClass] = {
    val upper = typeVariable.upperType match {
      case ScTypePolymorphicType(internal, _) => internal
      case tpe                                => tpe
    }

    upper.extractClass.filter { cls =>
      cls.qualifiedName != "scala.Any" && cls.qualifiedName != "java.lang.Object"
    }
  }

  /**
   * The upper bound of the abstract type constructor of `tpe`, applied to the type arguments of `tpe`, unless it is
   * `Any`, e.g. `SortedSet[Option[A]] with SortedSetOps[Option[A], CC, CC[Option[A]]]` for `CC[Option[A]]` with
   * `CC[X] <: SortedSet[X] with SortedSetOps[X, CC, CC[X]]`, the bound of which is `[X] SortedSet[X] with ...`,
   * together with the type parameter `CC`.
   */
  private def appliedUpperBound(tpe: ParameterizedType)(implicit context: Context): Option[(PsiTypeParameter, ScType)] = {
    val typeParameter = tpe.designator match {
      case tpt: TypeParameterType   => Some(tpt.typeParameter)
      case ScAbstractType(tp, _, _) => Some(tp)
      case _                        => None
    }

    typeParameter.filterNot(_.upperType.isAny).map { tp =>
      val applied = tp.upperType match {
        case ScTypePolymorphicType(body, typeParams) => ScSubstitutor.bind(typeParams, tpe.typeArguments)(body)
        case typeConstructor                        => ScParameterizedType(typeConstructor, tpe.typeArguments)
      }

      (tp.psiTypeParameter, applied)
    }
  }

  @scala.annotation.tailrec
  final def extractTypeParameters(tpe: ScType): Seq[TypeParameter] = tpe match {
    case ParameterizedType(des, _)         => extractTypeParameters(des)
    case AliasType(alias, _, _, _)         => alias.typeParameters.map(TypeParameter(_))
    case ScAbstractType(tp, _, _)          => tp.typeParameters
    case ScTypePolymorphicType(_, tparams) => tparams
    case UndefinedType(tparam, _)          => tparam.typeParameters
    case tpt: TypeParameterType            => tpt.typeParameters
    case other =>
      other.extractClass.fold(Seq.empty[TypeParameter])(_.getTypeParameters.instantiate)
  }

  private[psi] def unifiableKinds(lhs: ScType, rhs: ScType): Boolean =  {
    val lhsParams = extractTypeParameters(lhs)
    val rhsParams = extractTypeParameters(rhs)
    unifiableKinds(lhsParams, rhsParams)
  }

  def unifiableKinds(lhsParams: Iterable[TypeParameter], rhsParams: Iterable[TypeParameter]): Boolean = {
    lhsParams.size == rhsParams.size && lhsParams.zip(rhsParams).forall {
      case (l, r) => unifiableKinds(l.typeParameters, r.typeParameters)
    }
  }

  private sealed trait UnificationResult

  private object UnificationResult {
    case object TypeParameterBoundViolated              extends UnificationResult
    case object Failure                                 extends UnificationResult
    case class  Success(constraints: ConstraintsResult) extends UnificationResult
  }

}
