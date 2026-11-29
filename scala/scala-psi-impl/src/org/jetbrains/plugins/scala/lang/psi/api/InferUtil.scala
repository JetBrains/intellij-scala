package org.jetbrains.plugins.scala.lang.psi.api

import com.intellij.openapi.diagnostic.Logger
import com.intellij.psi.PsiElement
import com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.plugins.scala.extensions._
import org.jetbrains.plugins.scala.lang.macros.evaluator.{MacroContext, ScalaMacroEvaluator}
import org.jetbrains.plugins.scala.lang.psi.api.base._
import org.jetbrains.plugins.scala.lang.psi.api.expr.{MethodInvocation, ScAssignment, ScBlockExpr, ScExpression, ScFunctionExpr, ScGenericCall, ScParenthesisedExpr, ScPostfixExpr, ScTypedExpression, ScUnderScoreSectionUtil, ScUnderscoreSection}
import org.jetbrains.plugins.scala.lang.psi.api.statements.params.{ScParameter, ScTypeParam, TypeParamIdOwner}
import org.jetbrains.plugins.scala.lang.psi.api.statements.{ScExtension, ScFunction, ScFunctionExt, ScSignatureClause}
import org.jetbrains.plugins.scala.lang.psi.api.toplevel.ScNamedElement
import org.jetbrains.plugins.scala.lang.psi.api.toplevel.typedef.ScObject
import org.jetbrains.plugins.scala.lang.psi.impl.ScalaPsiElementFactory
import org.jetbrains.plugins.scala.lang.psi.implicits.ImplicitCollector.ImplicitState
import org.jetbrains.plugins.scala.lang.psi.implicits.{DivergenceChecker, ImplicitCollector}
import org.jetbrains.plugins.scala.lang.psi.light.LightContextFunctionParameter
import org.jetbrains.plugins.scala.lang.psi.types.Compatibility.{ApplicabilityCheckResult, Expression}
import org.jetbrains.plugins.scala.lang.psi.types.ConstraintSystem.SubstitutionBounds
import org.jetbrains.plugins.scala.lang.psi.types._
import org.jetbrains.plugins.scala.lang.psi.types.api._
import org.jetbrains.plugins.scala.lang.psi.types.api.designator.{DesignatorOwner, ScProjectionType}
import org.jetbrains.plugins.scala.lang.psi.types.nonvalue.{Parameter, ScMethodType, ScTypePolymorphicType}
import org.jetbrains.plugins.scala.lang.psi.types.recursiveUpdate.AfterUpdate.{ProcessSubtypes, ReplaceWith, Stop}
import org.jetbrains.plugins.scala.lang.psi.types.recursiveUpdate.ScSubstitutor
import org.jetbrains.plugins.scala.lang.psi.types.result.Typeable
import org.jetbrains.plugins.scala.lang.psi.{ElementScope, ScalaPsiUtil}
import org.jetbrains.plugins.scala.lang.resolve.{ResolveMode, ScalaResolveResult}
import org.jetbrains.plugins.scala.project._
import org.jetbrains.plugins.scala.util.SAMUtil

import scala.annotation.{tailrec, unused}
import scala.collection.immutable.ArraySeq
import scala.util.control.ControlThrowable

object InferUtil {
  private val LOG = Logger.getInstance("#org.jetbrains.plugins.scala.lang.psi.api.InferUtil$")

  private def isDebugImplicitParameters = LOG.isDebugEnabled

  @unused
  def logInfo(searchLevel: Int, message: => String): Unit = {
    val indent = Seq.fill(searchLevel)("  ").mkString
    //    println(indent + message)
    if (isDebugImplicitParameters) {
      LOG.debug(indent + message)
    }
  }

  case class ImplicitArgumentsClause(
    args:        Seq[ScalaResolveResult],
    constraints: ConstraintSystem,
    position:    ImplicitClausePosition
  ) {
    def isLeading: Boolean = position == ImplicitClausePosition.Leading
  }

  sealed trait ImplicitClausePosition
  object ImplicitClausePosition {
    case object Leading  extends ImplicitClausePosition
    case object Trailing extends ImplicitClausePosition
  }

  /**
   * Update given method type/context function type by applying it to implicit arguments.
   * Note: it will eagerly apply all encountered using/implicit clauses to arguments.
   *
   * @param tpe                  MethodType or PolymorphicType(MethodType) to be updated
   * @param inferAcrossClauses   whether the type parameters are inferred from all the argument clauses together, as
   *                             Scala 3 does, so that the implicit arguments only constrain them, as any arguments do,
   *                             see [[localTypeInferenceWithApplicabilityExt]]
   * @param followsAppliedClause whether an argument clause of the invocation is applied before the first implicit
   *                             clause, the type parameters it constrains are instantiated before the implicit search,
   *                             see [[typeParametersInstantiatedForImplicitSearch]]
   * @param isSelectionQualifier whether the invocation is the qualifier of a selection, e.g. `inv(1)` in
   *                             `inv(1).put("")` with `def inv[B](b: B)(using Unrelated): Inv[B]`, or an implicit
   *                             conversion of such a qualifier, the type parameters, which occur non-variantly in
   *                             the type after the last implicit clause, are left uninstantiated then in Scala 3,
   *                             see `isSelectionQualifier` of [[localTypeInferenceWithApplicabilityExt]]
   * @return                     updated type and sequence of implicit parameters
   */
  def updateTypeWithImplicitParameters(
    tpe:                    ScType,
    place:                  PsiElement,
    coreElement:            Option[ScNamedElement],
    canThrowSCE:            Boolean,
    fullInfo:               Boolean,
    throwOnAmbiguous:       Boolean           = true,
    implicitRecursionDepth: Int               = 0,
    updateDeep:             Boolean           = false,
    isLeadingClause:        Boolean           = false,
    capturedTypeParams:     Option[Seq[Long]] = None,
    inferAcrossClauses:     Boolean           = false,
    followsAppliedClause:   Boolean           = false,
    isSelectionQualifier:   Boolean           = false
  ): (ScType, Seq[ImplicitArgumentsClause]) = {
    implicit val elementScope: ElementScope = place.elementScope
    implicit val context: Context = Context(place)

    var implicitParameters             = Option.empty[Seq[ScalaResolveResult]]
    var updatedType                    = tpe
    var constraints                    = ConstraintSystem.empty
    var tparamsCapturedOnThisIteration = Seq.empty[Long]

    //We want to avoid accidentally solving implicit parameters that "belong"
    //to a different (than the one we started with) expression, e.g.
    //foo: [A] A => (using A) => [B] (using B);
    //foo(123)[String]; we want to solve first using Int clause, but not the second using String clause,
    //because it belongs to a different owner (ScGenericCall instead of MethodInvocation)
    //When an explicit type argument clause follows, save the captured type parameters and
    //stop recursion at new ones. Otherwise, later type clauses must also be inferred here.
    def doesNotCaptureNewTypeParams(newTps: Seq[TypeParameter]): Boolean = {
      val newIds = newTps.map(_.typeParamId)
      tparamsCapturedOnThisIteration = newIds

      val res = capturedTypeParams.forall { captured =>
        newIds.forall(captured.contains)
      }

      res
    }

    tpe.widen match {
      case t @ ScTypePolymorphicType(mt @ ScMethodType(retType, _, isImplicit), _)
        if !isImplicit && updateDeep =>
        // See SCL-3516
        val (updatedReturnType, appliedInner) =
          updateTypeWithImplicitParameters(
            t.copy(internalType = retType),
            place,
            coreElement,
            canThrowSCE,
            fullInfo             = fullInfo,
            updateDeep           = updateDeep,
            capturedTypeParams   = capturedTypeParams,
            inferAcrossClauses   = inferAcrossClauses,
            followsAppliedClause = followsAppliedClause,
            isSelectionQualifier = isSelectionQualifier
          )

        // Nothing to update, the type parameters are kept with the bounds narrowed by the preceding argument clauses
        // rather than being instantiated to the lower bounds, see withNarrowedTypeParameters
        if (appliedInner.isEmpty && inferAcrossClauses) return (tpe, appliedInner)

        updatedType = updatedReturnType match {
          case tpt: ScTypePolymorphicType =>
            // the type parameters, which are left uninstantiated for the selected member, remain type parameters
            // of the preceding clause as well
            val replaced =
              if (!isSelectionQualifier) t
              else {
                val remainingIds = tpt.typeParameters.map(_.typeParamId).toSet
                t.copy(typeParameters = t.typeParameters.filterNot(tp => remainingIds.contains(tp.typeParamId)))
              }

            val abstractSubst      = replaced.abstractOrLowerTypeSubstitutor
            val mtWithoutImplicits = mt.copy(result = tpt.internalType)

            t.copy(
              internalType   = abstractSubst(mtWithoutImplicits),
              typeParameters = tpt.typeParameters
            )
          case _ => //shouldn't be there
            t.copy(
              internalType =
                mt.copy(result = updatedReturnType)
            )
        }
        return (updatedType, appliedInner)
      case ScTypePolymorphicType(internal @ ImplicitMethodOrFunctionType(retType, params), typeParams)
      if doesNotCaptureNewTypeParams(typeParams) =>
        val splitMethodType = internal match {
          case cft @ ContextFunctionType(_, _) => cft
          case mt: ScMethodType =>
            params.reverse.foldLeft(retType) {
              case (tp: ScType, param: Parameter) =>
                ScMethodType(
                  tp,
                  Seq(param),
                  hasImplicitKW = mt.hasImplicitKW,
                  hasUsingKW = mt.hasUsingKW
                )(using mt.elementScope)

            }
          case other =>
            throw new IllegalStateException(
              s"Non context-function/method type returned from ImplicitMethodOrFunctionType: $other"
            )
        }

        // The type parameters of a qualifier, which are left uninstantiated for the selected member, are constrained by
        // the application, which is the qualifier, as by an applied clause, e.g. `T` of `bar(new Foo)` in
        // `bar(new Foo).invoke` with `def bar[T](x: T): Fn[T]` and `class Fn[T] { def invoke(implicit ev: T): T }`,
        // see QualifierTypeParameters
        val constrainedTypeParams =
          if (followsAppliedClause) typeParams
          else                      typeParams.filter(QualifierTypeParameters.isRenamed)

        val instantiatedTypeParameters =
          if (inferAcrossClauses)
            typeParametersInstantiatedForImplicitSearch(constrainedTypeParams, params)
              .map(tp =>
                tp -> instanceForImplicitSearch(tp)
              )
          else Seq.empty

        updatedType = withInstantiatedTypeParameters(
          ScTypePolymorphicType(splitMethodType, typeParams),
          instantiatedTypeParameters
        )

        // the instances are kept in the constraints of the clause, e.g. for the inferred type arguments of the invocation
        constraints = instantiatedTypeParameters.foldLeft(constraints) {
          case (constraints, (tp, instance)) =>
            constraints.withLower(tp, instance).withUpper(tp, instance)
        }

        val inferredParamsBuffer = ArraySeq.newBuilder[Parameter]
        val exprsBuffer          = ArraySeq.newBuilder[Compatibility.Expression]
        val resolveResultsBuffer = ArraySeq.newBuilder[ScalaResolveResult]
        val unresolvedBuffer     = ArraySeq.newBuilder[(Parameter, ScType)]

        //todo: do we need to execute this loop several times?
        var i = 0
        while (i < params.size) {
          i += 1
          updatedType match {
            case t @ ScTypePolymorphicType(ImplicitMethodOrFunctionType(retTypeSingle, paramsSingle), typeParamsSingle) =>
              val abstractSubstitutor = t.abstractOrLowerTypeSubstitutor

              val found =
                findImplicits(
                  paramsSingle,
                  coreElement,
                  place,
                  canThrowSCE,
                  throwOnAmbiguous,
                  implicitRecursionDepth,
                  abstractSubstitutor
                )

              // only the type after the last clause is the type of the qualifier of a selection, the type parameters
              // are left uninstantiated after the others anyway, see withNarrowedTypeParameters
              val (updatedWithLocalTypeInference, conformanceResult) =
                localTypeInferenceWithApplicabilityExt(
                  retTypeSingle,
                  found.inferredParams,
                  found.exprs,
                  typeParamsSingle,
                  canThrowSCE          = canThrowSCE || fullInfo,
                  scala3Inference      = inferAcrossClauses,
                  isSelectionQualifier = isSelectionQualifier
                )

              // In Scala 3 a found argument, which contradicts the bounds of the type parameters, is a problem of
              // the applicability check (see `contradictsConstraints` in `Compatibility`) rather than constraints,
              // which can't be solved, as in Scala 2, so it fails the inference the same way
              if (inferAcrossClauses && (canThrowSCE || fullInfo) && conformanceResult.problems.nonEmpty)
                throw new SafeCheckException

              updatedType            = updatedWithLocalTypeInference
              constraints           += conformanceResult.constraints
              inferredParamsBuffer ++= found.inferredParams
              exprsBuffer          ++= found.exprs
              resolveResultsBuffer ++= found.resolveResults
              unresolvedBuffer     ++= found.unresolved
          }
        }

        implicitParameters = Option(resolveResultsBuffer.result())
        val dependentSubst =
          FoundImplicits(
            inferredParamsBuffer.result(),
            exprsBuffer.result(),
            resolveResultsBuffer.result(),
            unresolvedBuffer.result()
          ).dependentSubstitutor
        updatedType        = dependentSubst(updatedType)
      case mt @ ScMethodType(retType, _, isImplicit)
        if !isImplicit && updateDeep =>
        // See SCL-3516
        val (updatedReturnType, appliedClauses) =
          updateTypeWithImplicitParameters(
            retType,
            place,
            coreElement,
            canThrowSCE,
            fullInfo             = fullInfo,
            updateDeep           = updateDeep,
            capturedTypeParams   = capturedTypeParams,
            inferAcrossClauses   = inferAcrossClauses,
            followsAppliedClause = followsAppliedClause,
            isSelectionQualifier = isSelectionQualifier
          )

        return (mt.copy(result = updatedReturnType), appliedClauses)
      case ImplicitMethodOrFunctionType(retType, params) =>
        val found =
          findImplicits(
            params,
            coreElement,
            place,
            canThrowSCE,
            throwOnAmbiguous,
            implicitRecursionDepth
          )

        implicitParameters = Option(found.resolveResults)
        updatedType        = retType
        val dependentSubst = found.dependentSubstitutor
        updatedType        = dependentSubst(updatedType)
      case _ =>
    }

    implicitParameters match {
      case Some(srrs) =>
        //the clauses that follow a type clause come after the type arguments applied to it, and are no longer leading
        val followingClausesAreLeading = isLeadingClause && !updatedType.is[ScTypePolymorphicType]

        val (resultType, appliedClauses) = updateTypeWithImplicitParameters(
          updatedType,
          place,
          coreElement,
          canThrowSCE,
          throwOnAmbiguous,
          fullInfo,
          implicitRecursionDepth,
          isLeadingClause    = followingClausesAreLeading,
          updateDeep         = updateDeep,
          capturedTypeParams =
            if ((isLeadingClause && place.is[ScGenericCall]) || hasExplicitTypeArgumentsFollowing(place))
              Some(tparamsCapturedOnThisIteration)
            else None,
          inferAcrossClauses   = inferAcrossClauses,
          followsAppliedClause = true,
          isSelectionQualifier = isSelectionQualifier
        )

        val clauseKind =
          if (isLeadingClause) ImplicitClausePosition.Leading
          else                 ImplicitClausePosition.Trailing

        val clause = ImplicitArgumentsClause(srrs, constraints, clauseKind)
        (resultType, clause +: appliedClauses)
      case None =>
        (updatedType, Seq.empty)
    }
  }

  /**
   * Scala 3 instantiates the type parameters, which the argument clauses applied before an implicit clause constrain
   * and which the parameter types of the implicit clause refer to, before searching for the implicit arguments, e.g.
   * {{{
   *   trait Foo[+A]
   *   given Foo[Int] = ???
   *   def foo[A](a: A)(using Foo[A])(b: A): A = a
   *   foo(1)("") // A = Int, so "" doesn't conform to it
   * }}}
   * The other type parameters are only constrained by the found implicit arguments, as by any arguments, e.g.
   * `A` is `Int | String` in `def bar[A](using Foo[A])(a: A): A = a; bar("")`.
   * See `tvarsInParams` and `instantiateSelected` in dotty's `Inferencing`.
   *
   * The type parameters with the bounds narrowed by the preceding clauses (see [[withNarrowedTypeParameters]]) are
   * considered to be constrained by them, unless the bounds are the declared ones.
   */
  private def typeParametersInstantiatedForImplicitSearch(
    typeParams: Seq[TypeParameter],
    params:     Seq[Parameter]
  ): Seq[TypeParameter] =
    typeParams.filter { tp =>
      (isConstrainedFromBelow(tp) || isConstrainedFromAbove(tp)) &&
        params.exists(param => tp.varianceInType(param.paramType) != Bivariant)
    }

  /**
   * `tpt` with the type parameters of `instances` replaced by them, so that they are no longer its type parameters.
   */
  private def withInstantiatedTypeParameters(
    tpt:       ScTypePolymorphicType,
    instances: Seq[(TypeParameter, ScType)]
  ): ScTypePolymorphicType =
    if (instances.isEmpty) tpt
    else {
      import org.jetbrains.plugins.scala.lang.psi.types.recursiveUpdate.SubtypeUpdater._

      val instantiatedIds = instances.map(_._1.typeParamId).toSet
      val substitutor     = ScSubstitutor.bind(instances.map(_._1), instances.map(_._2))

      ScTypePolymorphicType(
        substitutor(tpt.internalType),
        tpt
          .typeParameters
          .filterNot(tp => instantiatedIds.contains(tp.typeParamId))
          .map(_.update(substitutor))
      )
    }

  /**
   * The instance of a type parameter for an implicit search, see [[typeParametersInstantiatedForImplicitSearch]],
   * as `instDecision` with `minimizeSelected` in dotty's `Inferencing` decides it: the lower bound, unless only
   * the upper bound is constrained or the lower bound is `Nothing`, otherwise the upper bound, e.g. `AnyVal` in
   * {{{
   *   def foo[A >: Int](c: Contra[A])(using TC[A])(b: A): A = b
   *   foo(new Contra[AnyVal])(true) // A >: Int <: AnyVal after the first clause
   * }}}
   * dotty doesn't instantiate a type parameter with neither bound, such a type parameter is never selected though.
   * The lower bound is widened, as the compiler widens an instance (see `ConstraintHandling.instanceType` in dotty,
   * [[Widening.widenInferred]]), e.g. `T` of `implicit class InfixAppend[T: SemiGroup](self: T)` is `String` rather
   * than `"abc"` for `"abc" |+| "def"`, so that a `SemiGroup[String]` is found.
   */
  private def instanceForImplicitSearch(tp: TypeParameter)(implicit context: Context): ScType = {
    // dotty's `direction <= 0`
    val minimize = isConstrainedFromBelow(tp) || !isConstrainedFromAbove(tp)

    if (minimize && !tp.lowerType.isNothing) Widening.widenInferred(tp.lowerType, Option.unless(tp.upperType.isAny)(tp.upperType))
    else                                     tp.upperType
  }

  /**
   * Whether the lower bound of `tp` is narrowed from the declared one, e.g. by the preceding argument clauses,
   * see [[withNarrowedTypeParameters]].
   */
  private def isConstrainedFromBelow(tp: TypeParameter): Boolean =
    !tp.lowerType.isNothing && (tp.psiTypeParameter match {
      case declared: ScTypeParam => !declared.lowerBound.exists(_.equiv(tp.lowerType))
      case _                     => true
    })

  /**
   * Whether the upper bound of `tp` is narrowed from the declared one, e.g. by the preceding argument clauses,
   * see [[withNarrowedTypeParameters]].
   */
  private def isConstrainedFromAbove(tp: TypeParameter): Boolean =
    !tp.upperType.isAny && (tp.psiTypeParameter match {
      case declared: ScTypeParam => !declared.upperBound.exists(_.equiv(tp.upperType))
      case _                     => true
    })

  @tailrec
  private[psi] def hasExplicitTypeArgumentsFollowing(place: PsiElement): Boolean = place.getContext match {
    case generic: ScGenericCall => generic.referencedExpr == place
    case parens: ScParenthesisedExpr => hasExplicitTypeArgumentsFollowing(parens)
    case _ => false
  }

  /**
   * Outcome of the search for the implicit arguments of a single clause.
   *
   * @param inferredParams parameters an argument was found for, aligned with `exprs`
   * @param exprs          types of the found arguments
   * @param resolveResults one result per parameter, including the not found and ambiguous ones
   * @param unresolved     parameters no argument was found for, with the searched for type
   */
  private case class FoundImplicits(
    inferredParams: Seq[Parameter],
    exprs:          Seq[Compatibility.Expression],
    resolveResults: Seq[ScalaResolveResult],
    unresolved:     Seq[(Parameter, ScType)]
  ) {
    /**
     * Substitutor for a result type depending on the implicit parameters, e.g. the `x.type` of
     * `summon[T](using x: T): x.type`.
     *
     * Parameters without an argument are substituted with the type that was searched for, so that
     * a failed search leaves an approximation of the result type (`Int`) instead of a reference to
     * a parameter which is not there (`x.type`) and which conforms to nothing.
     */
    def dependentSubstitutor: ScSubstitutor = {
      val (unresolvedParams, unresolvedTypes) = unresolved.unzip
      ScSubstitutor
        .paramToExprType(inferredParams, exprs)
        .followed(ScSubstitutor.paramToType(unresolvedParams, unresolvedTypes))
    }
  }

  private def findImplicits(
    params:                 Seq[Parameter],
    coreElement:            Option[ScNamedElement],
    place:                  PsiElement,
    canThrowSCE:            Boolean,
    throwOnAmbiguous:       Boolean,
    implicitRecursionDepth: Int           = 0,
    abstractSubstitutor:    ScSubstitutor = ScSubstitutor.empty
  ): FoundImplicits = {

    implicit val projectContext: ProjectContext = place.getProject
    implicit val context: Context = Context(place)

    val inferredParams   = ArraySeq.newBuilder[Parameter]
    val exprs            = ArraySeq.newBuilder[Compatibility.Expression]
    val resolveResults   = ArraySeq.newBuilder[ScalaResolveResult]
    val unresolvedParams = ArraySeq.newBuilder[(Parameter, ScType)]
    val paramsIterator   = params.iterator

    // A parameter type may refer to a preceding parameter of the clause, e.g. `ev` in
    // `(using mirror: Mirror.ProductOf[A], ev: value.type <:< mirror.MirroredElemTypes)`, which is substituted by
    // the found argument, or by the type searched for, if there is none, as in `dependentSubstitutor`
    var precedingArguments = ScSubstitutor.empty

    def addPrecedingArgument(param: Parameter, argumentType: ScType): Unit =
      precedingArguments = precedingArguments.followed(ScSubstitutor.paramToType(Seq(param), Seq(argumentType)))

    while (paramsIterator.hasNext) {
      val param     = paramsIterator.next()
      val paramType = abstractSubstitutor(precedingArguments(param.paramType))

      val isParamToDepTypedMethod = param.psiParam.exists { psiParam =>
        val functionOwner = PsiTreeUtil.getContextOfType(psiParam, classOf[ScFunction]).toOption
        functionOwner.exists(ScalaPsiUtil.isParamReferencedInMethodSig(psiParam, _))
      }

      val implicitState =
        ImplicitState(
          place,
          paramType,
          paramType,
          coreElement,
          isImplicitConversion    = false,
          recursionDepth          = implicitRecursionDepth,
          extensionData           = None,
          fullInfo                = false,
          previousDivergenceStack = Option(DivergenceChecker.currentStack)
        )

      val collector = new ImplicitCollector(implicitState)
      val results   = collector.collect()

      if (results.length == 1) {
        val srr = results.head
        if (canThrowSCE && !srr.isApplicable()) throw new SafeCheckException

        val evaluator = ScalaMacroEvaluator.getInstance(projectContext)

        val resultType =
          evaluator.checkMacro(
            srr.getElement,
            MacroContext(place, Option(paramType))
          ).orElse(
            extractImplicitParameterType(srr, preserveSingletonType = isParamToDepTypedMethod)
          )

        inferredParams  += param
        exprs          ++= resultType.map(Expression(_))
        resolveResults  += srr
        resultType.foreach(addPrecedingArgument(param, _))
      } else {
        val compilerGenerated = SyntheticImplicitInstances.compilerGeneratedInstance(paramType, place)

        val result = compilerGenerated.getOrElse {
          if (param.isDefault && param.paramInCode.nonEmpty) {
            new ScalaResolveResult(param.paramInCode.get)
          } else if (canThrowSCE && (throwOnAmbiguous || results.isEmpty))  {
            throw new SafeCheckException
          } else {
            val problem =
              if (results.isEmpty)
                NotFoundImplicitParameter(paramType)
              else
                AmbiguousImplicitParameters(results)

            val psiParam = param.paramInCode.getOrElse(
              ScalaPsiElementFactory.createParameterFromText(
                param.name + " : Int",
                ScalaFeaturesProvider.forPsiOrDefault(place)
              )
            )

            new ScalaResolveResult(
              psiParam,
              problems            = Seq(problem),
              implicitSearchState = Option(implicitState)
            )
          }
        }

        resolveResults += result

        compilerGenerated match {
          case Some(srr) =>
            val resultType = srr.inferredType.getOrElse(paramType)
            inferredParams += param
            exprs          += Expression(resultType)
            addPrecedingArgument(param, resultType)
          case None =>
            unresolvedParams += ((param, paramType.removeAbstracts))
            addPrecedingArgument(param, paramType.removeAbstracts)
        }
      }
    }

    FoundImplicits(
      inferredParams.result(),
      exprs.result(),
      resolveResults.result(),
      unresolvedParams.result()
    )
  }

  /**
   * Widens singleton types of implicit parameters in `tpe` that hide one of `typeParams`, so that
   * an expected type checked against `tpe` can constrain that type parameter before implicit search.
   *
   * `scala.Predef.summon[T](using x: T): x.type` returns `T` under the singleton type of its own
   * parameter, where no substitutor reaches it: `x.type` mentions `x`, not `T`. Checking it against
   * the expected type of `val r: RecordLike[Int] = summon` therefore yields no constraint at all and
   * leaves `T` uninstantiated, while the compiler solves `T <: RecordLike[Int]` here. Widening the
   * singleton to its underlying `T` restores that.
   *
   * Explicit parameters are inferred from their arguments. Widening their singleton result types
   * can unnecessarily constrain a type parameter to the expected singleton type (SCL-25897).
   * Only implicit parameters that expose a type parameter are widened.
   */
  private def exposeTypeParametersBehindSingletons(tpe: ScType, typeParams: Seq[TypeParameter]): ScType =
    if (typeParams.isEmpty) tpe
    else {
      val typeParamIds = typeParams.map(_.typeParamId).toSet

      def mentionsTypeParameter(tpe: ScType): Boolean = tpe.subtypeExists {
        case TypeParameterType(typeParameter) => typeParamIds.contains(typeParameter.typeParamId)
        case _                                => false
      }

      def isImplicitParameter(designator: DesignatorOwner): Boolean = designator.element match {
        case parameter: ScParameter => parameter.isImplicit
        case _                      => false
      }

      tpe.recursiveUpdate {
        case designator: DesignatorOwner if designator.isSingleton && isImplicitParameter(designator) =>
          val widened = Widening.widenSingleton(designator)

          if ((widened ne designator) && mentionsTypeParameter(widened)) {
            ReplaceWith(widened)
          } else {
            ProcessSubtypes
          }
        case _ =>
          ProcessSubtypes
      }
    }

  /**
   * Updates polymorphic type according to `expectedType`
   */
  def updateAccordingToExpectedType(
    _nonValueType:            ScType,
    filterTypeParams:         Boolean,
    expectedType:             Option[ScType],
    expr:                     PsiElement,
    canThrowSCE:              Boolean,
    shouldTruncateMethodType: Boolean = true
  ): ScType = {
    implicit val projectContext: ProjectContext = expr
    implicit val context: Context = Context(expr)

    val Unit = projectContext.stdTypes.Unit

    val shouldTruncateImplicitParameters = expectedType match {
      case Some(ContextFunctionType(_, _)) => false
      case _                               => true
    }

    val ptUnwrapped = expectedType match {
      case Some(ContextFunctionType(retTpe, _)) => retTpe.toOption
      case other                                => other
    }

    @tailrec
    def shouldSearchImplicit(t: ScType, ptConstraints: ConstraintSystem, first: Boolean = true): Boolean = t match {
      case ScMethodType(_, params, isImplicit) if isImplicit =>
        !first &&  // implicit method type on top level means explicit implicit argument
          params.forall(p => p.paramType.subtypeExists {
            case tpt: TypeParameterType => ptConstraints.isApplicable(tpt.typeParamId)
            case _                      => false
          })
      case ScTypePolymorphicType(internalType, _) => shouldSearchImplicit(internalType, ptConstraints, first = first)
      case ScMethodType(returnType, _, _)         => shouldSearchImplicit(returnType, ptConstraints, first = false)
      case _                                      => false
    }

    def implicitSearchFails(tp: ScType): Boolean = expr match {
      case e: ScExpression =>
        val appliedClauses = e.updatedWithImplicitArguments(tp, checkExpectedType = false, updateDeep = true)._2
        appliedClauses.exists {
          _.args.exists {
            case srr if srr.isNotFoundImplicitParameter  => true
            case srr if srr.isAmbiguousImplicitParameter =>
              // we found several implicits, but not all type parameters are fully inferred yet, it may be fine
              tp.asOptionOf[ScTypePolymorphicType].exists(_.typeParameters.isEmpty)
            case _                                       => false
          }
        }
      case _ => false
    }

    def cantFindImplicitsFor(tp: ScType, ptConstraints: ConstraintSystem): Boolean =
      shouldSearchImplicit(tp, ptConstraints) && implicitSearchFails(tp)

    def doLocalTypeInference(tpt: ScTypePolymorphicType, expected: ScType): ScType = {
      val ScTypePolymorphicType(internal, typeParams) = tpt: @unchecked

      val sameDepth = internal match {
        case m: ScMethodType =>
          truncateMethodType(
            m,
            expr,
            shouldTruncateImplicitParameters,
            shouldTruncateMethodType
          )
        case _ => internal
      }

      val valueType          = exposeTypeParametersBehindSingletons(sameDepth.inferValueType, typeParams)
      val expectedParam      = Parameter("", None, expected, expected)
      val expressionToUpdate = Expression(ScSubstitutor.bind(typeParams)(UndefinedType(_)).apply(valueType))

      val (inferredWithExpected, conformanceResult) =
        localTypeInferenceWithApplicabilityExt(
          internal,
          Seq(expectedParam),
          Seq(expressionToUpdate),
          typeParams,
          shouldUndefineParameters = false,
          canThrowSCE              = canThrowSCE,
          filterTypeParams         = filterTypeParams
        )

      val subst =
        if (!filterTypeParams) {
          val fullyInferedTypeParameters =
            inferredWithExpected
              .typeParameters
              .filter(p => p.lowerType.equiv(p.upperType))

          ScSubstitutor.bind(fullyInferedTypeParameters)(_.lowerType)
        } else ScSubstitutor.empty

      val result = subst(inferredWithExpected)

      /** See
       * [[scala.tools.nsc.typechecker.Typers.Typer.adapt#adaptToImplicitMethod]]
       *
       * If there is not found implicit for type parameters inferred using expected type,
       * rollback type inference, it may be fixed later with implicit conversion.
       *
       * Scala 3 doesn't: the implicit arguments are searched for with the result type constrained by the expected
       * type, see `constrainResult` in `Application.init` in dotty's `Applications`.
       */
      if (!expr.isInScala3File && cantFindImplicitsFor(result, conformanceResult.constraints)) _nonValueType
      else                                                                                     result
    }

    val nonValueType = (_nonValueType, ptUnwrapped) match {
      case (tpt: ScTypePolymorphicType, Some(expected)) if !expected.equiv(Unit) =>
        doLocalTypeInference(tpt, expected)
      case _                                                                     =>
        _nonValueType
    }

    if (!expr.is[ScExpression])
      return nonValueType

    // interim fix for SCL-3905.
    def applyImplicitViewToResult(
      mt: ScMethodType,
      expectedType: Option[ScType],
      fromSAM: Boolean = false,
      fromMethodInvocation: Boolean = false
    ): ScMethodType = {
      implicit val elementScope: ElementScope = mt.elementScope
      val ScMethodType(result, params, _) = mt: @unchecked

      expr match {
        case _: MethodInvocation if !fromMethodInvocation =>
          result match {
            case methodType: ScMethodType =>
              val resultNew = applyImplicitViewToResult(methodType, expectedType, fromSAM, fromMethodInvocation = true)
              mt.copy(result = resultNew)
            case _ => mt
          }
        case _ =>
          expectedType match {
            case Some(expected) if result.conforms(expected) => mt
            case Some(FunctionType(expectedRet, expectedParams)) if expectedParams.length == params.length =>
              if (expectedRet.equiv(Unit)) { //value discarding
                mt.copy(result = Unit)
              }
              else {
                result match {
                  case methodType: ScMethodType =>
                    val resultNew = applyImplicitViewToResult(methodType, Some(expectedRet), fromSAM)
                    return mt.copy(result = resultNew)
                  case _ =>
                }

                import literals.ScNullLiteral
                val nullLiteral = ScalaPsiElementFactory.createExpressionWithContextFromText(
                  "null",
                  expr.getContext,
                  expr
                ).asInstanceOf[ScNullLiteral]
                ScNullLiteral(nullLiteral) = result

                val updatedResultType = nullLiteral.getTypeAfterImplicitConversion(expectedOption = Some(expectedRet))

                expr.asInstanceOf[ScExpression].setAdditionalExpression(Some(nullLiteral, expectedRet))

                mt.copy(result = updatedResultType.tr.getOrElse(result))
              }
            case _ => mt
          }
      }
    }

    nonValueType match {
      case tpt@ScTypePolymorphicType(mt: ScMethodType, _) =>
        val canConform = if (!filterTypeParams) {
          val subst         = tpt.abstractTypeSubstitutor
          val withAbstracts = subst(mt).asInstanceOf[ScMethodType]
          truncateMethodType(withAbstracts, expr, shouldTruncateImplicitParameters, shouldTruncateMethodType)
        } else truncateMethodType(mt, expr, shouldTruncateImplicitParameters, shouldTruncateMethodType)

        if (ptUnwrapped.forall(canConform.conforms)) tpt
        else tpt.copy(internalType = applyImplicitViewToResult(mt, ptUnwrapped))
      case mt: ScMethodType =>
        applyImplicitViewToResult(mt, ptUnwrapped)
      case t => t
    }
  }

  //truncate method type to have a chance to conform to expected
  private def truncateMethodType(
    tpe:                              ScType,
    expr:                             PsiElement,
    shouldTruncateImplicitParameters: Boolean,
    shouldTruncateMethodType:         Boolean
  ): ScType = {
    // A type clause after an argument clause, which only Scala 3 has, e.g. `[B <: A]` in
    // `def get[A](x: A)[B <: A](using y: B): A`, is looked through, as its type arguments are inferred as well, unless
    // they are given explicitly, which a generic call does, so that the expected type of `get(1)` constrains `A`,
    // before the implicit argument for `y` is searched for, see `constrainResult` in dotty's `ProtoTypes`.
    // Its type parameters are instantiated with the value type, see `doLocalTypeInference`.
    def withoutImplicitClause(internal: ScType): ScType = if (shouldTruncateImplicitParameters) {
      internal match {
        case ScMethodType(retType, _, true) => withoutImplicitClause(retType)
        case m @ ScMethodType(retType, params, false) =>
          ScMethodType(withoutImplicitClause(retType), params)(using m.elementScope)
        case tpt @ ScTypePolymorphicType(internalType, _) =>
          tpt.copy(internalType = withoutImplicitClause(internalType))
        case other => other
      }
    } else internal

    @tailrec
    def countParameterLists(invocation: MethodInvocation, acc: Int = 1): Int =
      invocation.getEffectiveInvokedExpr match {
        case inv: MethodInvocation => countParameterLists(inv, acc + 1)
        case _                     => acc
      }

    def removeNComponents(tp: ScType, n: Int): ScType = tp match {
      case ScMethodType(resTpe, _, _) if n > 0 => removeNComponents(resTpe, n - 1)
      case tpt @ ScTypePolymorphicType(internalType, _) if n > 0 =>
        tpt.copy(internalType = removeNComponents(internalType, n))
      case _ => tp
    }

    @tailrec
    def removeEmptyClauses(tp: ScType): ScType = tp match {
      case ScMethodType(result, params, _) if params.isEmpty => removeEmptyClauses(result)
      case _ => tp
    }

    val withoutImplicits = withoutImplicitClause(tpe)

    if (!shouldTruncateMethodType) withoutImplicits
    else
      expr match {
        case _: ScPostfixExpr =>
          withoutImplicits //SCL-17198
        case _: ConstructorInvocationLike =>
          // A constructor auto-applies the remaining empty clauses; they do not make
          // its result a Function0 when constraining it against the expected type.
          removeEmptyClauses(removeNComponents(withoutImplicits, 1))
        case inv: MethodInvocation =>
          removeNComponents(withoutImplicits, countParameterLists(inv))
        case _ =>
          withoutImplicits
    }
  }

  def extractImplicitParameterType(
    result:                ScalaResolveResult,
    preserveSingletonType: Boolean = false
  ): Option[ScType] =
    result.inferredType.orElse {
      val ScalaResolveResult(element, substitutor) = result: @unchecked

      val maybeType = element match {
        case lightParam: LightContextFunctionParameter =>
          lightParam.contextFunctionParameterType.toOption
        case obj: ScObject => obj.`type`().toOption
        case param: ScParameter =>
          if (preserveSingletonType) ScalaType.designator(param).toOption
          else                       param.outsideParamType.toOption
        case elem @ (_: patterns.ScBindingPattern | _: ScFieldId) =>
          val fromType = result.fromType

          if (preserveSingletonType) {
            fromType match {
              case Some(tpe) => ScProjectionType(tpe, elem).toOption
              case None      => ScalaType.designator(elem).toOption
            }
          } else elem.asInstanceOf[Typeable].`type`().toOption
        case function: ScFunction =>
          val extensionOwner = result.exportedInExtension
          functionTypeNoImplicits(function, extensionOwner)
      }

      maybeType.map(substitutor)
    }

  def localTypeInference(
    retType:                  ScType,
    params:                   Seq[Parameter],
    exprs:                    Seq[Expression],
    typeParams:               Seq[TypeParameter],
    shouldUndefineParameters: Boolean = true,
    canThrowSCE:              Boolean = false,
    filterTypeParams:         Boolean = true
  )(implicit context: Context): ScTypePolymorphicType =
    localTypeInferenceWithApplicabilityExt(
      retType,
      params,
      exprs,
      typeParams,
      shouldUndefineParameters,
      canThrowSCE,
      filterTypeParams
    )._1

  class SafeCheckException extends ControlThrowable

  private[psi] def constraintsWithTypeParameterBounds(
    constraints: ConstraintSystem,
    bounds:      SubstitutionBounds,
    typeParams:  Seq[TypeParameter]
  )(implicit context: Context): ConstraintSystem = {
    val substitutor  = bounds.substitutor
    val typeParamIds = typeParams.map(_.typeParamId).toSet

    def hasRecursiveTypeParams(tpe: ScType): Boolean =
      tpe.hasRecursiveTypeParameters(typeParamIds)

    typeParams.foldLeft(constraints) { (un, typeParameter) =>
      val typeParamId  = typeParameter.typeParamId
      val substedLower = substitutor(typeParameter.lowerType)
      val substedUpper = substitutor(typeParameter.upperType)

      var result = un

      if (un.isApplicable(typeParameter) || !substedLower.isNothing) {
        if (!substedLower.isNothing && !hasRecursiveTypeParams(substedLower)) {
          result = result
            .withLower(typeParameter, substedLower)
            .withTypeParamId(typeParamId)
        }
        if (!substedUpper.isAny && !hasRecursiveTypeParams(substedUpper)) {
          result = result
            .withUpper(typeParameter, substedUpper)
            .withTypeParamId(typeParamId)
        }

        val lowerTypeParamId =
          substedLower
            .asOptionOf[TypeParameterType]
            .map(_.typeParamId)
            .filter(typeParamIds.contains)

        val upperTypeParamId =
          substedUpper
            .asOptionOf[TypeParameterType]
            .map(_.typeParamId)
            .filter(typeParamIds.contains)

        val substedTypeParameter = substitutor(TypeParameterType(typeParameter))

        if (!hasRecursiveTypeParams(substedTypeParameter)) {
          upperTypeParamId.foreach { id =>
            result = result
              .withLower(id, substedTypeParameter)
              .withTypeParamId(id)
          }

          lowerTypeParamId.foreach { id =>
            result = result
              .withUpper(id, substedTypeParameter)
              .withTypeParamId(id)
          }
        }
      }

      result
    }
  }

  /**
   * @param scala3Inference whether the type parameters are inferred as Scala 3 does:
   *                         - the arguments are typed in the order of the parameters, so that the function literals
   *                           with missing parameter types instantiate the type parameters, which their parameter
   *                           types refer to, see [[ParameterOrderArgumentTyper]],
   *                         - the arguments are checked against the bounds of the type parameters, which include
   *                           the constraints of the preceding argument clauses and of the expected type, and against
   *                           the arguments before them, see `boundedTypeParameters` of
   *                           [[Compatibility.checkMethodApplicability]],
   *                         - the type parameters are left uninstantiated, when `retType` is a method type or
   *                           a polymorphic one, i.e. another argument clause or a type clause follows, e.g. after
   *                           the using clause of `extension [A](a: A)(using Unrelated) def ext[B](b: B, c: A)`,
   *                           see [[withNarrowedTypeParameters]]
   * @param isSelectionQualifier whether the invocation is the qualifier of a selection, the type parameters, which occur
   *                             non-variantly in `retType`, are left uninstantiated then in Scala 3 as well, see
   *                             [[withNarrowedTypeParameters]]
   */
  def localTypeInferenceWithApplicabilityExt(
    retType:                  ScType,
    params:                   Seq[Parameter],
    exprs:                    Seq[Expression],
    typeParams:               Seq[TypeParameter],
    shouldUndefineParameters: Boolean               = true,
    canThrowSCE:              Boolean               = false,
    filterTypeParams:         Boolean               = true,
    paramSubst:               Option[ScSubstitutor] = None,
    scala3Inference:          Boolean               = false,
    isSelectionQualifier:     Boolean               = false
  )(implicit context: Context): (ScTypePolymorphicType, ApplicabilityCheckResult) = {
    implicit val projectContext: ProjectContext = retType.projectContext

    val typeParamIds       = typeParams.map(_.typeParamId).toSet
    val followedByClause   = retType.is[ScMethodType, ScTypePolymorphicType]
    val qualifiesSelection = isSelectionQualifier && !followedByClause
    val deferInstantiation = scala3Inference && (followedByClause || qualifiesSelection)

    // See SCL-3052, SCL-3058
    // This corresponds to use of `isCompatible` in `Infer#methTypeArgs` in scalac, where `isCompatible` uses `weak_<:<`
    val undefSubst: ScSubstitutor =
      if (shouldUndefineParameters) ScSubstitutor.bind(typeParams)(UndefinedType(_))
      else                          ScSubstitutor.empty

    val eTpeSubst = paramSubst.getOrElse(
      ScTypePolymorphicType(retType, typeParams).abstractTypeSubstitutor
    )

    def withUndefinedTypes(p: Parameter): Parameter =
      p.copy(
        paramType    = undefSubst(p.paramType),
        expectedType = eTpeSubst(p.paramType),
        defaultType  = p.defaultType.map(undefSubst)
      )

    val paramsWithUndefTypes = params.map(withUndefinedTypes)
    val boundedTypeParams    = if (scala3Inference) typeParams else Seq.empty

    val builder =
      Compatibility.applicabilityCheckResultBuilder(
        paramsWithUndefTypes,
        exprs,
        withImplicits         = true,
        shapesOnly            = false,
        boundedTypeParameters = boundedTypeParams
      )

    // Scala 3 types the arguments in the order of the parameters, if a function literal among them may instantiate
    // the type parameters, see ParameterOrderArgumentTyper; `instantiatedIds` are the type parameters it instantiates
    val (conformanceResult @ ApplicabilityCheckResult(problems, constraints, _, _), instantiatedIds) =
      builder.parameterOrderMatches match {
        case Some(matches) if scala3Inference && typeParams.nonEmpty && matches.exists(isFunctionLiteral) =>
          val typing           = new ParameterOrderArgumentTyper(params, typeParams, builder, withUndefinedTypes)
          val argumentProblems = matches.flatMap(typing.processArgument)
          val result           = builder.result(argumentProblems)

          (
            result.copy(constraints = result.constraints + typing.instantiationConstraints),
            typing.instantiatedTypeParameters
          )
        case _ =>
          val result =
            Compatibility.checkMethodApplicability(
              paramsWithUndefTypes,
              exprs,
              withImplicits         = true,
              shapesOnly            = false,
              boundedTypeParameters = boundedTypeParams
            )

          (result, Set.empty[Long])
      }

    val tpe = if (problems.isEmpty) {
      constraints.substitutionBounds(canThrowSCE, widenInferredTypeArguments = true) match {
        case Some(bounds) if deferInstantiation =>
          withNarrowedTypeParameters(
            retType,
            typeParams,
            constraints,
            bounds,
            instantiatedIds,
            canThrowSCE,
            isSelectionQualifier = qualifiesSelection
          )
        case Some(bounds @ SubstitutionBounds(_, lowerMap, upperMap)) =>
          val unSubst = bounds.substitutor
          if (!filterTypeParams) {

            def combineBounds(tp: TypeParameter, isLower: Boolean): ScType = {
              val bound        = if (isLower) tp.lowerType else tp.upperType
              val substedBound = unSubst(bound)
              val boundsMap    = if (isLower) lowerMap else upperMap

              val combine: (ScType, ScType) => ScType = if (isLower) _ `lub` _ else _ `glb` _

              boundsMap.get(tp.typeParamId) match {
                case Some(fromMap) =>
                  val mayCombine = !substedBound.equiv(fromMap) &&
                    !substedBound.hasRecursiveTypeParameters(typeParamIds)

                  if (mayCombine) combine(substedBound, fromMap)
                  else            fromMap
                case _ => substedBound
              }
            }

            val undefiningSubstitutor = ScSubstitutor.bind(typeParams)(UndefinedType(_))

            ScTypePolymorphicType(retType, typeParams.map { tp =>
              val lower = combineBounds(tp, isLower = true)
              val upper = combineBounds(tp, isLower = false)

              val boundsConformanceCheck =
                undefiningSubstitutor(lower).conforms(
                  undefiningSubstitutor(upper),
                  ConstraintSystem.empty,
                  checkWeak = true
                )

              if (canThrowSCE && !boundsConformanceCheck.isRight)
                throw new SafeCheckException

              TypeParameter(
                tp.psiTypeParameter, /* doesn't important here */
                tp.typeParameters,
                lower,
                upper
              )
            })
          } else {
            val newConstraints =
              constraintsWithTypeParameterBounds(constraints, bounds, typeParams)

            val notInferred =
              if (!retType.isValue) Seq.empty
              else
                typeParams.filter(tp =>
                  tp.varianceInType(retType).isContravariant &&
                    !newConstraints.isApplicable(tp)
                )

            val contrSubst = ScSubstitutor.bind(notInferred)(tp => unSubst(tp.upperType))

            import org.jetbrains.plugins.scala.lang.psi.types.recursiveUpdate.SubtypeUpdater._

            def updateWithSubst(sub: ScSubstitutor): ScTypePolymorphicType = ScTypePolymorphicType(
              sub(retType),
              typeParams.filter { tp =>
                val removeMe = newConstraints.isApplicable(tp.typeParamId)

                if (removeMe && canThrowSCE) {
                  tp.psiTypeParameter match {
                    case typeParam: ScTypeParam =>
                      val tpt     = TypeParameterType(typeParam)
                      val substed = sub(tpt)

                      val kindsMatch =
                        tpt.typeParameters.isEmpty ||
                          substed.isAny ||
                          TypeVariableUnification.unifiableKinds(tpt, substed)

                      if (!kindsMatch) throw new SafeCheckException
                    case _ => ()
                  }
                }
                !removeMe
              }.map(_.update(sub))
            )

            newConstraints
              .substitutionBounds(canThrowSCE = true, widenInferredTypeArguments = true)
              .map(_.substitutor) match {
              case Some(substitutor)    => updateWithSubst(substitutor.followed(contrSubst))
              case None if !canThrowSCE => updateWithSubst(unSubst.followed(contrSubst))
              case None                 => throw new SafeCheckException
            }
          }
        case None => throw new SafeCheckException
      }
    } else ScTypePolymorphicType(retType, typeParams)

    (withFollowingTypeClauseMerged(tpe), conformanceResult)
  }

  /**
   * `tpt` with the type parameters of the type clause, which follows its own type parameters, appended to those of
   * the type clause, e.g. `[B, A >: Int] (b: B, c: A) => (A, B)` rather than `[A >: Int] [B] (b: B, c: A) => (A, B)`
   * for `1.both` after its using clause with `extension [A](a: A)(using Unrelated) def both[B](b: B, c: A): (A, B)`,
   * as the type of a reference to such an extension method has them in that order, see `convertBindToType` in
   * `ScReferenceExpressionImpl`. A nested polymorphic type isn't applicable, and the explicit type arguments are bound
   * to the leading type parameters, see `substPolymorphicType` in `ScGenericCallImpl`.
   */
  private def withFollowingTypeClauseMerged(tpt: ScTypePolymorphicType): ScTypePolymorphicType = tpt match {
    case ScTypePolymorphicType(following: ScTypePolymorphicType, typeParams) =>
      following.copy(typeParameters = following.typeParameters ++ typeParams)
    case _ => tpt
  }

  /**
   * Scala 3 doesn't instantiate the type parameters after an argument clause, which is followed by another one,
   * as Scala 2 does, but accumulates the constraints of all the clauses, e.g. `A` is `Int | String` in
   * {{{
   *   def foo[A](a: A)(b: A): A = a
   *   foo(1)("")
   * }}}
   * So the type parameters are kept in the type of the invocation, with their bounds narrowed to the constraints
   * of the clause, for the following clauses to be inferred against them. A type parameter is still instantiated,
   * i.e. replaced by its instance, if a parameter type of a function literal with missing parameter types refers to it,
   * as the parameter types of the function literal have to be fully defined, see `isFullyDefined` in
   * `Typer.typedFunctionValue` in dotty, e.g. the type of `foo(1)(x => x)` is `(b: Int): Int` in
   * {{{
   *   def foo[A](a: A)(f: A => Int)(b: A): A = a
   *   foo(1)(x => x)("") // A = Int, so "" doesn't conform to it
   * }}}
   *
   * The same goes for the last argument clause of the qualifier of a selection, the type parameters, which occur
   * non-variantly in the type of the qualifier or in the bounds of such type parameters (see [[variancesWithBounds]]),
   * are left uninstantiated, so that the arguments of the selected member constrain them, while the others are
   * instantiated, as `interpolateTypeVars` in dotty's `Inferencing` does, e.g.
   * the type of `fold0(List.empty)` is `[B >: List[Nothing]] (Int => B) => B` in
   * {{{
   *   implicit class OptionOps[A](val that: Option[A]) { def fold0[B](ifEmpty: => B): (A => B) => B }
   *   Option(1).fold0(List.empty).apply(_ => List("string")) // B = List[String]
   * }}}
   *
   * @param instantiatedTypeParamsIds the type parameters, which the function literals instantiate, see
   *                                  [[ParameterOrderArgumentTyper]]
   * @param isSelectionQualifier      whether `retType` is the type of the qualifier of a selection
   */
  private def withNarrowedTypeParameters(
    retType:                   ScType,
    typeParams:                Seq[TypeParameter],
    constraints:               ConstraintSystem,
    bounds:                    SubstitutionBounds,
    instantiatedTypeParamsIds: Set[Long],
    canThrowSCE:               Boolean,
    isSelectionQualifier:      Boolean
  )(implicit context: Context): ScTypePolymorphicType = {
    implicit val projectContext: ProjectContext = retType.projectContext

    val constraintsWithBounds = constraintsWithTypeParameterBounds(constraints, bounds, typeParams)

    val solved =
      constraintsWithBounds
        .substitutionBounds(canThrowSCE = true, widenInferredTypeArguments = true) match {
      case Some(solvedBounds)  => solvedBounds
      case None if canThrowSCE => throw new SafeCheckException
      case None                => bounds
    }

    val narrowedTypeParams = typeParams.map { tp =>
      val id = tp.typeParamId

      // The type parameters, which are inferred from below, are instantiated to the widened lower bound, see
      // ConstraintSystem.substitutionBounds, which is also the lower bound to infer the following clauses against.
      def lower = if (solved.lowerMap.contains(id)) solved.tvMap(id) else tp.lowerType
      def upper = solved.upperMap.getOrElse(id, tp.upperType)

      if (solved.lowerMap.contains(id) || solved.upperMap.contains(id))
        TypeParameter(tp.psiTypeParameter, tp.typeParameters, lower, upper)
      else tp
    }

    // The type parameters, which the function literals instantiate, are replaced by their solution, which differs from
    // the instance a function literal is typed with, if that one is improved, see instantiateFunctionLiteralFormal.
    // An unconstrained one is replaced by its upper bound, which the function literal is typed with.
    val instances = typeParams.collect {
      case tp if instantiatedTypeParamsIds.contains(tp.typeParamId) =>
        tp -> solved.tvMap.getOrElse(tp.typeParamId, tp.upperType)
    }

    // The type parameters of the qualifier of a selection, which occur co- or contravariantly in its type, including
    // the bounds of the other type parameters (see variancesWithBounds), are instantiated from below or from above
    // respectively, and those, which don't occur in it, from below, if they have a lower bound, and from above
    // otherwise, as `instantiateTypeVars` in dotty's `Inferencing` does
    val interpolated =
      if (!isSelectionQualifier) Seq.empty
      else {
        val open      = narrowedTypeParams.filterNot(tp => instantiatedTypeParamsIds.contains(tp.typeParamId))
        val variances = variancesWithBounds(retType, open)

        open.flatMap { tp =>
          variances.get(tp.typeParamId) match {
            case Some(variance) if variance.isInvariant => None
            case Some(variance) if variance.isCovariant => Option(tp -> tp.lowerType)
            case Some(_)                                => Option(tp -> tp.upperType)
            case None if !tp.lowerType.isNothing        => Option(tp -> tp.lowerType)
            case None                                   => Option(tp -> tp.upperType)
          }
        }
      }

    withInstantiatedTypeParameters(
      ScTypePolymorphicType(retType, narrowedTypeParams),
      instances ++ interpolated
    )
  }

  /**
   * The variances of `typeParams`, which occur in `tpe`, including the occurrences in the bounds of the type parameters,
   * which occur in it, as these bounds affect their solution, see `variances` in dotty's `Inferencing`:
   *  - the lower bound of a covariant one, at the variance of the occurrence,
   *  - the upper bound of a contravariant one, at the flipped variance of the occurrence,
   *  - both bounds of an invariant one, as invariant.
   *
   * E.g. `A` is invariant in `Inv[B]` with `B <: A`, so that it's left uninstantiated, as `B` is.
   * The type parameters, which occur in neither, are absent.
   */
  private[psi] def variancesWithBounds(tpe: ScType, typeParams: Seq[TypeParameter]): Map[Long, Variance] = {
    def occurrences(in: ScType, variance: Variance): Map[Long, Variance] =
      typeParams.flatMap { tp =>
        val inType = tp.varianceInType(in)
        Option.unless(inType.isBivariant)(tp.typeParamId -> variance * inType)
      }.toMap

    def merged(variances: Map[Long, Variance], others: Map[Long, Variance]): Map[Long, Variance] =
      others.foldLeft(variances) { case (result, (id, variance)) =>
        result.updated(id, result.get(id).fold(variance)(_ & variance))
      }

    @tailrec
    def propagated(variances: Map[Long, Variance]): Map[Long, Variance] = {
      val result = typeParams.foldLeft(variances) { (result, tp) =>
        variances.get(tp.typeParamId).fold(result) { variance =>
          val fromLower = if (variance.isContravariant) Map.empty[Long, Variance] else occurrences(tp.lowerType, variance)
          val fromUpper = if (variance.isCovariant) Map.empty[Long, Variance] else occurrences(tp.upperType, variance)

          merged(merged(result, fromLower), fromUpper)
        }
      }

      if (result == variances) variances
      else                     propagated(result)
    }

    propagated(occurrences(tpe, Covariant))
  }

  /**
   * Whether the argument is a function literal with missing parameter types, see [[ResolveMode.isDeferred]].
   */
  private[psi] def isFunctionLiteral(argumentMatch: Compatibility.ArgumentMatch): Boolean = argumentMatch match {
    case Compatibility.ArgumentMatch.Explicit(_, _, Expression(argument), _) => ResolveMode.isDeferred(argument)
    case _                                                                   => false
  }

  /**
   * Types the arguments of an argument clause one by one, in the order of the parameters, as Scala 3 does (see
   * `matchArgs` in dotty's `Applications`), so that a function literal with missing parameter types instantiates the
   * type parameters, which its parameter types refer to, from the constraints of the preceding arguments, before it is
   * typed (see [[instantiateFunctionLiteralFormal]]), e.g. `A` is instantiated to `Int` in
   * {{{
   *   def foo[A](a: A, f: A => Int, b: A): A = a
   *   foo(1, x => x, "") // so "" doesn't conform to it
   * }}}
   * The parameter types of the following arguments refer to the instances instead of the type parameters, so that the
   * arguments are adapted to and checked against them, e.g. by an implicit conversion.
   *
   * @param params  the parameters, which refer to `typeParams`
   * @param builder the builder of the result of checking the arguments against the `toCheck`ed parameters
   * @param toCheck the parameter, an argument is checked against, e.g. with the type parameters undefined
   */
  private[psi] final class ParameterOrderArgumentTyper(
    params:     Seq[Parameter],
    typeParams: Seq[TypeParameter],
    builder:    Compatibility.ApplicabilityCheckResultBuilder,
    toCheck:    Parameter => Parameter
  )(implicit context: Context) {
    private var instances       = Map.empty[TypeParameter, ScType]
    private var instantiatedIds = Set.empty[Long]

    /** The ids of the type parameters, which the function literals instantiate */
    def instantiatedTypeParameters: Set[Long] = instantiatedIds

    /** The constraints, which fix the type parameters to their instances */
    def instantiationConstraints: ConstraintSystem =
      instances.foldLeft(ConstraintSystem.empty) { case (constraints, (tp, instance)) =>
        constraints.withLower(tp, instance).withUpper(tp, instance)
      }

    /**
     * The parameter of `argumentMatch`, which refers to the instances of the type parameters, the preceding
     * function literals instantiate. For a function literal, also instantiates the type parameters, which its
     * parameter types refer to, see [[instantiateFunctionLiteralFormal]].
     */
    def parameterOf(argumentMatch: Compatibility.ArgumentMatch): Parameter = {
      val substitutor = ScSubstitutor.bind(instances.keys.toSeq)(instances)
      val param       = params(argumentMatch.parameterIndex)

      val withInstances =
        if (instances.isEmpty) param
        else
          param.copy(
            paramType    = substitutor(param.paramType),
            expectedType = substitutor(param.expectedType),
            defaultType  = param.defaultType.map(substitutor)
          )

      argumentMatch match {
        case Compatibility.ArgumentMatch.Explicit(_, _, Expression(argument), _) if ResolveMode.isDeferred(argument) =>
          implicit val projectContext: ProjectContext = argument

          val instantiation =
            instantiateFunctionLiteralFormal(
              argument,
              withInstances.paramType,
              typeParams,
              typeParameterBounds(builder.constraints)
            )

          instances       ++= instantiation.fixed
          instantiatedIds ++= instantiation.instantiatedIds

          withInstances.copy(
            paramType    = instantiation(withInstances.paramType),
            expectedType = instantiation(withInstances.expectedType)
          )
        case _ => withInstances
      }
    }

    /**
     * Types the argument of `argumentMatch` against its parameter (see [[parameterOf]]) and adds it to the builder,
     * see [[Compatibility.ApplicabilityCheckResultBuilder.addArgument]].
     *
     * @return the problems of the argument
     */
    def processArgument(argumentMatch: Compatibility.ArgumentMatch): Seq[ApplicabilityProblem] =
      builder.addArgument(argumentMatch, toCheck(parameterOf(argumentMatch)))
  }

  /**
   * The lower and the upper bound of a type parameter, which `constraints` narrow its declared bounds to.
   */
  private[psi] def typeParameterBounds(
    constraints: ConstraintSystem
  )(implicit projectContext: ProjectContext, context: Context): TypeParameter => (ScType, ScType) = {
    val solved = constraints.substitutionBounds(canThrowSCE = false)

    tp => solved match {
      case Some(bounds) =>
        val id = tp.typeParamId
        (
          bounds.lowerMap.get(id).fold(tp.lowerType)(_.lub(tp.lowerType)),
          bounds.upperMap.get(id).fold(tp.upperType)(_.glb(tp.upperType))
        )
      case None =>
        (tp.lowerType, tp.upperType)
    }
  }

  /**
   * The ids of those of `typeParams`, which have to be instantiated before `literal`, a function literal with missing
   * parameter types, is typed against `formal`. Scala 3 requires the types of the parameters without a type annotation
   * to be fully defined (see `isFullyDefined` in `Typer.typedFunctionValue` in dotty), so these are the type parameters,
   * which the corresponding parameter types of `formal` refer to, see [[untypedParameterTypes]]. The type parameters,
   * which only the result type of `formal` refers to, are inferred from the body of `literal` instead. E.g. with
   * {{{
   *   def foo[A, B, C](f: (A, List[B]) => C): C
   * }}}
   *  - `foo((a, bs) => 1)` gives `A` and `B`,
   *  - `foo((a: String, bs) => a)` gives `B`, since `a` has a type.
   *
   * `C` is inferred from the body in both cases. `formal` may be a function, a context function, a partial function or
   * a SAM type.
   */
  private def typeParametersInstantiatedByFunction(
    literal:    ScExpression,
    formal:     ScType,
    typeParams: Seq[TypeParameter]
  )(implicit context: Context): Set[Long] = {
    val typeParamIds = typeParams.map(_.typeParamId).toSet

    def typeParamIdsIn(tpe: ScType): Set[Long] = {
      var ids = Set.empty[Long]
      tpe.visitRecursively {
        case UndefinedType(tp, _)   => ids += tp.typeParamId
        case tpt: TypeParameterType => ids += tpt.typeParamId
        case _                      =>
      }
      ids.intersect(typeParamIds)
    }

    untypedParameterTypes(
      literal,
      functionParameterTypes(formal, literal)
    ).flatMap(typeParamIdsIn).toSet
  }

  /**
   * `formal`, the type a function literal with missing parameter types is typed against, with the type parameters,
   * which the parameter types of the function literal refer to, instantiated, as Scala 3 does before typing the function
   * literal (see `isFullyDefined` in `Typer.typedFunctionValue` in dotty), e.g. `B` is instantiated to `Int` in
   * `foldLeft[B](z: B)(op: (B, A) => B)` for `xs.foldLeft(0)((acc, x) => acc + x)`.
   *
   * A type parameter is instantiated to its lower bound, unless it is `Nothing`, otherwise to its upper bound, e.g. `Any`
   * for `def foo[A](f: A => Int, a: A): A; foo(x => 1, 1)`. A type parameter, which appears invariantly in `formal`,
   * is instantiated to an "improved" type instead:
   * `Nothing` in covariant positions is replaced with a fresh type variable and, since Scala 3.4, a singleton type or
   * a reference to an object is widened to its parents, e.g. `B` is instantiated to `Option[?X]` rather than to
   * `None.type` for `xs.foldLeft(None)((acc, x) => Some(x))` (see `IsFullyDefinedAccumulator.improve` in dotty).
   * Since the fresh type variable can't be represented in the parameter types of the function literal, it is
   * approximated by its lower bound `Nothing` there, while the type parameter is still inferred from the result
   * of the function literal, i.e. the result type of `formal` keeps referring to it.
   *
   * The type parameters, which the bound a type parameter is instantiated to refers to, are instantiated as well, see
   * `IsFullyDefinedAccumulator` in dotty, e.g. `A` and `B` are instantiated to `Int` in
   * {{{
   *   def foo[A, B <: A](a: A, f: B => Int, c: A): A = a
   *   foo(1, x => 1, "") // so "" doesn't conform to `A`
   * }}}
   * A type parameter, the bound of which refers to the type parameter itself, e.g. `A <: Ordered[A]`, is instantiated
   * from below instead, i.e. to `Nothing`, unless it is constrained from below.
   *
   * @param bounds the lower and the upper bound of a type parameter
   */
  private[psi] def instantiateFunctionLiteralFormal(
    literal:    ScExpression,
    formal:     ScType,
    typeParams: Seq[TypeParameter],
    bounds:     TypeParameter => (ScType, ScType)
  )(implicit context: Context): FunctionLiteralInstantiation = {
    val referencedIds = typeParametersInstantiatedByFunction(literal, formal, typeParams)

    if (referencedIds.isEmpty) FunctionLiteralInstantiation.empty(literal)
    else {
      implicit val projectContext: ProjectContext = literal

      val typeParamsById     = typeParams.map(tp => tp.typeParamId -> tp).toMap
      val typeParamIds       = typeParamsById.keySet
      val widensToParents    = literal.scalaLanguageLevelOrDefault >= ScalaLanguageLevel.Scala_3_4
      var instances          = Map.empty[TypeParameter, ScType]
      var parameterInstances = Map.empty[TypeParameter, ScType]
      var resultInstances    = Map.empty[TypeParameter, ScType]

      // `bound` with the type parameters it refers to instantiated, `None` if it refers to one of `chain`, the type
      // parameters, the instances of which are being computed, i.e. if there is a cycle
      def instantiatedIn(bound: ScType, chain: Set[Long]): Option[ScType] =
        if (!bound.hasRecursiveTypeParameters(typeParamIds)) Option(bound)
        else if (bound.hasRecursiveTypeParameters(chain))    None
        else
          Option(bound.updateRecursively {
            case tpt: TypeParameterType if typeParamIds.contains(tpt.typeParamId) =>
              instanceOf(typeParamsById(tpt.typeParamId), chain + tpt.typeParamId)
          })

      def instanceOf(tp: TypeParameter, chain: Set[Long]): ScType = instances.getOrElse(tp, {
        val (lower, upper) = bounds(tp)
        val upperInstance  = instantiatedIn(upper, chain)

        val instance = Option.unless(lower.isNothing)(lower).flatMap(instantiatedIn(_, chain)) match {
          case Some(lowerInstance) => Widening.widenInferred(lowerInstance, Some(upperInstance.getOrElse(Any)))
          // an unconstrained type parameter is maximized, see `inferredFromTarget` in dotty's `Typer`, unless
          // the upper bound refers to it
          case None                => upperInstance.getOrElse(Nothing)
        }

        instances += tp -> instance
        instance
      })

      typeParams.filter(tp => referencedIds.contains(tp.typeParamId)).foreach { tp =>
        val (lower, upper) = bounds(tp)
        val instance       = instanceOf(tp, Set(tp.typeParamId))

        val improved =
          if (!lower.isNothing && tp.varianceInType(formal).isInvariant) {
            val upperInstance = instantiatedIn(upper, Set(tp.typeParamId)).getOrElse(Any)
            val widened       = if (widensToParents) widenToParents(instance) else instance

            Option.when((widened ne instance) || hasCovariantNothing(widened))(widened).filter(_.conforms(upperInstance))
          } else None

        improved match {
          case Some(improvedInstance) if !isSAMType(formal) =>
            parameterInstances += tp -> improvedInstance
          case _ =>
            parameterInstances += tp -> instance
            resultInstances    += tp -> instance
        }
      }

      // the type parameters, which only the instances refer to
      instances.foreach {
        case (tp, instance) if !referencedIds.contains(tp.typeParamId) =>
          parameterInstances += tp -> instance
          resultInstances    += tp -> instance
        case _ =>
      }

      FunctionLiteralInstantiation(parameterInstances, resultInstances)(using literal.elementScope)
    }
  }

  /**
   * The instantiation of the type parameters for a function literal, see [[instantiateFunctionLiteralFormal]].
   *
   * @param parameterInstances the instances in the parameter types of the function literal
   * @param fixed              the instances, which aren't "improved", so that the type parameters are fixed to them
   */
  private[psi] final case class FunctionLiteralInstantiation(
    parameterInstances: Map[TypeParameter, ScType],
    fixed:              Map[TypeParameter, ScType]
  )(implicit elementScope: ElementScope) {
    def instantiatedIds: Set[Long] = parameterInstances.keySet.map(_.typeParamId)

    /** `formal`, the type the function literal is typed against, with the type parameters instantiated */
    def apply(formal: ScType)(implicit context: Context): ScType =
      if (parameterInstances.isEmpty) formal
      else {
        val parameterSubst = ScSubstitutor.bind(parameterInstances.keys.toSeq)(parameterInstances)
        val resultSubst    = ScSubstitutor.bind(fixed.keys.toSeq)(fixed)

        formal match {
          case FunctionType(result, params)        => FunctionType((resultSubst(result), params.map(parameterSubst)))
          case ContextFunctionType(result, params) => ContextFunctionType((resultSubst(result), params.map(parameterSubst)))
          case PartialFunctionType(result, param)  => PartialFunctionType((resultSubst(result), parameterSubst(param)))
          case _                                   => resultSubst(formal)
        }
      }
  }

  private[psi] object FunctionLiteralInstantiation {
    def empty(place: PsiElement): FunctionLiteralInstantiation =
      FunctionLiteralInstantiation(Map.empty, Map.empty)(using place.elementScope)
  }

  private def isSAMType(formal: ScType)(implicit context: Context): Boolean = formal match {
    case FunctionType(_, _) | ContextFunctionType(_, _) | PartialFunctionType(_, _) => false
    case _                                                                          => true
  }

  /**
   * A singleton type or a reference to an object widened to its parents, which aren't transparent.
   */
  private def widenToParents(tpe: ScType)(implicit context: Context): ScType = tpe match {
    case designator: DesignatorOwner if designator.isSingleton =>
      designator.element match {
        case obj: ScObject =>
          obj.superTypes.filterNot(_.isTransparent) match {
            case Seq()       => tpe
            case Seq(parent) => parent
            case parents     => ScCompoundType(parents)(using tpe.projectContext)
          }
        case _ => Widening.widenSingleton(tpe)
      }
    case literal: ScLiteralType => literal.wideType
    case _                      => tpe
  }

  private def hasCovariantNothing(tpe: ScType): Boolean = {
    var found = false
    tpe.recursiveVarianceUpdate(Covariant) {
      case (nothing, Covariant) if nothing.isNothing =>
        found = true
        Stop
      case _ =>
        ProcessSubtypes
    }
    found
  }

  /**
   * The parameter types of a function, partial function or SAM type, which a function literal is typed against.
   */
  private def functionParameterTypes(
    tpe:   ScType,
    place: PsiElement
  )(implicit context: Context): Seq[ScType] = tpe match {
    case FunctionType(_, params)        => params
    case ContextFunctionType(_, params) => params
    case PartialFunctionType(_, param)  => Seq(param)
    case _ =>
      SAMUtil.SAMToFunctionType(tpe, place) match {
        case Some(FunctionType(_, params)) => params
        case _                             => Seq.empty
      }
  }

  /**
   * The parameter types, which `literal` has to take from `formals`, the parameter types of the function type it is
   * typed against, i.e. those of its parameters without a type annotation. The type parameters these types refer to
   * have to be instantiated before `literal` is typed, see [[typeParametersInstantiatedByFunction]]. E.g. with
   * {{{
   *   def foo[A, B](f: (A, B) => Int): Int
   * }}}
   * the formals are `A` and `B`, and
   *  - `foo((a: String, b) => 1)` gives `B`, since `a` has a type,
   *  - `foo((a, b) => 1)` gives `A` and `B`, the same as `foo { (a, b) => 1 }` and `foo(f = (a, b) => 1)`,
   *    since blocks, parentheses and named arguments are looked through.
   *
   * If `literal` doesn't have a parameter for each of the formals, there are no type annotations to match them with,
   * so all of `formals` are returned, e.g. `(A, B)` for both `bar((a, b) => 1)`, which is untupled, and
   * `bar { case (a, b) => 1 }` with `def bar[A, B](f: ((A, B)) => Int): Int`. In placeholder syntax, a placeholder with
   * a type ascription has a type, e.g. with `def delegate[T](f: T => Unit): Unit`, `delegate(push(out, _: U))` gives
   * nothing, while `delegate(push(out, _))` gives `T`. `literal` is expected to have a parameter without a type,
   * see [[ResolveMode.isDeferred]].
   */
  @tailrec
  private def untypedParameterTypes(
    literal: ScExpression,
    formals: Seq[ScType]
  ): Seq[ScType] = literal match {
    case assignment: ScAssignment if assignment.referenceName.isDefined =>
      assignment.rightExpression match {
        case Some(right) => untypedParameterTypes(right, formals)
        case None        => Seq.empty
      }
    case parenthesised: ScParenthesisedExpr =>
      parenthesised.innerElement match {
        case Some(inner) => untypedParameterTypes(inner, formals)
        case None        => Seq.empty
      }
    case block: ScBlockExpr if !block.hasCaseClauses =>
      block.resultExpression match {
        case Some(result) => untypedParameterTypes(result, formals)
        case None         => Seq.empty
      }
    case function: ScFunctionExpr if function.parameters.length == formals.length =>
      function.parameters.zip(formals).collect {
        case (parameter, formal) if parameter.typeElement.isEmpty => formal
      }
    case _ if ScUnderScoreSectionUtil.isUnderscoreFunction(literal) =>
      val placeholders = ScUnderScoreSectionUtil.underscores(literal)

      def hasType(placeholder: ScUnderscoreSection): Boolean = placeholder.getContext match {
        case typed: ScTypedExpression => typed.expr == placeholder && typed.typeElement.isDefined
        case _                        => false
      }

      if (placeholders.length != formals.length) formals
      else
        placeholders.zip(formals).collect {
          case (placeholder, formal) if !hasType(placeholder) => formal
        }
    case _ => formals
  }

  def functionTypeNoImplicits(function: ScFunction, extensionOwner: Option[ScExtension] = None): Option[ScType] = {
    val retType = function.returnType.toOption

    collectReverseParamTypesNoImplicits(function, extensionOwner).flatMap {
      params =>
        implicit val scope: ElementScope = ElementScope(function)
        retType.map(params.foldLeft(_)((res, params) => FunctionType(res, params)))
    }
  }

  private def collectReverseParamTypesNoImplicits(
    function:       ScFunction,
    extensionOwner: Option[ScExtension] = None
  ): Option[Seq[Seq[ScType]]] = {
    val builder = Seq.newBuilder[Seq[ScType]]
    val owner   = extensionOwner.orElse(function.extensionMethodOwner)

    //Two cases:
    //1. implicit def foo(x: Foo)(using Bar): Baz = ???
    //   simply drop implicit/using clauses, result: Foo => Baz
    //2. extension (using Bar)(x: Foo)(using Baz) { def foo(x: Int)(using Qux): String = ??? }
    //   drop implicit/using clauses from the extension itself, leave target method untouched
    //   result: Foo => Int => using Qux => String
    //NOTE: right-associative extensions
    //https://nightly.scala-lang.org/docs/reference/contextual/right-associative-extension-methods.html
    val clauses = owner match {
      case Some(ext) =>
        val (extensionClauses, functionClauses) =
          function.effectiveSignatureClausesWithExtension(Option(ext))

        val extensionClausesWithoutImplicits =
          extensionClauses.collect {
            case ScSignatureClause.TermClause(clause) if !clause.isImplicit => clause
          }

        val functionTermClauses =
          functionClauses.collect {
            case ScSignatureClause.TermClause(clause) => clause
          }

        extensionClausesWithoutImplicits ++ functionTermClauses
      case None => function.effectiveParameterClauses.filterNot(_.isImplicit)
    }

    //for performance
    var idx = clauses.length - 1
    while (idx >= 0) {
      val cl         = clauses(idx)
      val parameters = cl.parameters
      val paramTypes = parameters.flatMap(_.`type`().toOption)

      if (paramTypes.size != parameters.size) return None
      else                                    builder += paramTypes
      idx -= 1
    }

    Option(builder.result())
  }
}
