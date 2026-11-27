package org.jetbrains.plugins.scala.lang.resolve.processor

import com.intellij.psi.*
import com.intellij.psi.impl.light.LightDefaultConstructor
import org.jetbrains.plugins.scala.extensions.*
import org.jetbrains.plugins.scala.lang.psi.ScalaPsiUtil
import org.jetbrains.plugins.scala.lang.psi.api.base.*
import org.jetbrains.plugins.scala.lang.psi.api.base.types.ScTypeArgument
import org.jetbrains.plugins.scala.lang.psi.api.expr.*
import org.jetbrains.plugins.scala.lang.psi.api.statements.*
import org.jetbrains.plugins.scala.lang.psi.api.statements.ScFunction.CommonNames
import org.jetbrains.plugins.scala.lang.psi.api.statements.params.TypeParamIdOwner
import org.jetbrains.plugins.scala.lang.psi.api.toplevel.typedef.{ScObject, ScTypeDefinition}
import org.jetbrains.plugins.scala.lang.psi.api.toplevel.{ScTypeParametersOwner, ScTypedDefinition}
import org.jetbrains.plugins.scala.lang.psi.impl.ScPackageImpl
import org.jetbrains.plugins.scala.lang.psi.impl.toplevel.synthetic.ScSyntheticFunction
import org.jetbrains.plugins.scala.lang.psi.types.*
import org.jetbrains.plugins.scala.lang.psi.types.Compatibility.{ApplicabilityCheckResult, Expression, MatchedParameter}
import org.jetbrains.plugins.scala.lang.psi.types.api.*
import org.jetbrains.plugins.scala.lang.psi.types.api.designator.{ScDesignatorType, ScProjectionType}
import org.jetbrains.plugins.scala.lang.psi.types.nonvalue.{Parameter, ScMethodType, ScTypePolymorphicType}
import org.jetbrains.plugins.scala.lang.psi.types.recursiveUpdate.ScSubstitutor
import org.jetbrains.plugins.scala.lang.psi.types.result.*
import org.jetbrains.plugins.scala.lang.resolve.MethodTypeProvider.*
import org.jetbrains.plugins.scala.lang.resolve.ResolveUtils.PsiElementForExpectedTypesEx
import org.jetbrains.plugins.scala.lang.resolve.ScalaResolveState.ResolveStateExt
import org.jetbrains.plugins.scala.lang.resolve.processor.MethodResolveProcessor.InvocationClause
import org.jetbrains.plugins.scala.lang.resolve.{ResolveMode, ResolveTargets, ScalaResolveResult, ScalaResolveResultUtils, StdKinds}
import org.jetbrains.plugins.scala.project.{ProjectContext, ProjectPsiElementExt}
import org.jetbrains.plugins.scala.util.SAMUtil

import scala.annotation.tailrec

class MethodResolveProcessor(
  override val ref:           PsiElement,
  val refName:                String,
  val invocationClauses:      Seq[InvocationClause],
  val prevTypeInfo:           Seq[TypeParameter],
  override val kinds:         Set[ResolveTargets.Value] = StdKinds.methodRef,
  val expectedOption:         () => Option[ScType]      = () => None,
  val isUnderscore:           Boolean                   = false,
  val resolveMode:            ResolveMode               = ResolveMode.Full,
  val constructorResolve:     Boolean                   = false,
  val enableTupling:          Boolean                   = false,
  val noImplicitsForArgs:     Boolean                   = false,
  val selfConstructorResolve: Boolean                   = false,
  val nameArgForDynamic:      Option[String]            = None
) extends ResolveProcessor(kinds, ref, refName) {

  private def checkAccessibility: Boolean = accessibility

  private def place: PsiElement = getPlace

  private def typeArgsForArgClause(argClauseIdx: Int): Seq[ScTypeArgument] =
    invocationClauses.lift(argClauseIdx).map(
      _.targs.getOrElse(Seq.empty)
    ).getOrElse(Seq.empty)

  private def valueArgsForArgClause(argClauseIdx: Int): Option[Seq[Expression]] =
    invocationClauses.lift(argClauseIdx).flatMap(_.args)

  def copy(
    ref:                    PsiElement                = ref,
    refName:                String                    = refName,
    invocationClauses:      Seq[InvocationClause]     = invocationClauses,
    prevTypeInfo:           Seq[TypeParameter]        = prevTypeInfo,
    kinds:                  Set[ResolveTargets.Value] = kinds,
    expectedOption:         () => Option[ScType]      = expectedOption,
    isUnderscore:           Boolean                   = isUnderscore,
    resolveMode:            ResolveMode               = resolveMode,
    constructorResolve:     Boolean                   = constructorResolve,
    enableTupling:          Boolean                   = enableTupling,
    noImplicitsForArgs:     Boolean                   = noImplicitsForArgs,
    selfConstructorResolve: Boolean                   = selfConstructorResolve,
    nameArgForDynamic:      Option[String]            = nameArgForDynamic
  ): MethodResolveProcessor = new MethodResolveProcessor(
    ref,
    refName,
    invocationClauses,
    prevTypeInfo,
    kinds,
    expectedOption,
    isUnderscore,
    resolveMode,
    constructorResolve,
    enableTupling,
    noImplicitsForArgs,
    selfConstructorResolve,
    nameArgForDynamic
  )

  private def isDynamic: Boolean                 = nameArgForDynamic.nonEmpty
  private def useScala3OverloadingRules: Boolean = ref.isInScala3File

  def isShapeResolve: Boolean = resolveMode == ResolveMode.Shape

  /**
   * `unresolved`, the unresolved type parameters of a candidate (see [[ScalaResolveResult.unresolvedTypeParameters]]),
   * with the type parameters of [[prevTypeInfo]], which aren't among them yet, e.g. the uninstantiated type parameters
   * of the qualifier, which are type parameters of the selected member as well. The receiver of an extension method
   * or of an implicit conversion narrows them already, see `openTypeParametersNarrowedByReceiver` in `ImplicitCollector`.
   */
  def withPrevTypeInfo(unresolved: Option[Seq[TypeParameter]]): Option[Seq[TypeParameter]] =
    if (prevTypeInfo.isEmpty) unresolved
    else {
      val present    = unresolved.getOrElse(Seq.empty)
      val presentIds = present.map(_.typeParamId).toSet
      val missing    = prevTypeInfo.filterNot(tp => presentIds.contains(tp.typeParamId))

      if (missing.isEmpty) unresolved
      else                 Option(missing ++ present)
    }

  /**
   * @return true, if `argument` is only checked by its shape, see [[ResolveMode]]
   */
  private def checksByShape(argument: ScExpression): Boolean = resolveMode match {
    case ResolveMode.Shape  => true
    case ResolveMode.Narrow => ResolveMode.isDeferred(argument)
    case ResolveMode.Full   => false
  }

  override protected def execute(namedElement: PsiNamedElement)
                                (implicit state: ResolveState): Boolean = {

    def implFunction: Option[ScalaResolveResult]             = state.implicitConversion
    def implType: Option[ScType]                             = state.implicitConversionResultType
    def implScopeType: Option[ScType]                        = state.implicitScopeType
    def isExtensionFromGiven: Boolean                        = state.isExtensionFromGiven
    def isNamedParameter: Boolean                            = state.isNamedParameter
    def fromType: Option[ScType]                             = state.fromType
    def unresolvedTypeParameters: Option[Seq[TypeParameter]] = state.unresolvedTypeParams
    def renamed: Option[String]                              = state.renamed
    def forwardReference: Boolean                            = state.isForwardRef
    def extensionMethod: Boolean                             = state.isExtensionMethod
    def extensionContext: Option[ScExtension]                = state.extensionContext
    def intersectedReturnType: Option[ScType]                = state.intersectedReturnType
    def importsUsed                                          = state.importsUsed
    def exportedInfo                                         = state.exportedInfo

    if (nameMatches(namedElement) || constructorResolve) {
      val accessible = isNamedParameter || isAccessible(namedElement, ref)
      if (accessibility && !accessible) return true

      val s =
        state.substitutorWithThisType(namedElement.findContextOfType(classOf[PsiClass]).orNull)

      val resultBuilder: PsiNamedElement => ScalaResolveResult = e =>
        new ScalaResolveResult(
          e,
          s,
          importsUsed,
          renamed,
          implicitConversion             = implFunction,
          implicitConversionResultType   = implType,
          fromType                       = fromType,
          isNamedParameter               = isNamedParameter,
          isAccessible                   = accessible,
          isForwardReference             = forwardReference,
          unresolvedTypeParameters       = withPrevTypeInfo(unresolvedTypeParameters),
          isExtensionCall                = extensionMethod,
          extensionContext               = extensionContext,
          matchClauseSubstitutor         = state.matchClauseSubstitutor,
          intersectedReturnType          = intersectedReturnType,
          exportedInfo                   = exportedInfo,
          implicitScopeType              = implScopeType,
          isExtensionFromGiven           = isExtensionFromGiven,
        )

      namedElement match {
        case m: PsiMethod                                                   => addResult(resultBuilder(m))
        case o: ScObject if o.isPackageObject                               =>  // do not resolve to package object
        case obj: ScObject if ref.getParent.is[ScMethodCall, ScGenericCall] => addResult(resultBuilder(obj))
        case target @ (_: PsiClass | _: ScTypeAliasDefinition)
          if ref.isInScala3Module && ref.getParent.is[ScMethodCall, ScGenericCall] =>

          val targetCls = target match {
            case alias: ScTypeAliasDefinition =>
              val rhsOption = alias.aliasedType.toOption
              rhsOption.flatMap(_.extractClass)
            case cls: PsiClass                => Some(cls)
          }

          targetCls.foreach { cls =>
            // process constructor proxies
            val constructors = cls.constructors match {
              case Seq() =>
                LightDefaultConstructor.create(cls).toOption.toSeq
              case other => other
            }

            val withAccessibilityCheck =
              constructors.view.map { cons =>
                new ScalaResolveResult(
                  cons,
                  ScSubstitutor.empty,
                  importsUsed,
                  renamed,
                  implicitConversion           = implFunction,
                  implicitConversionResultType = implType,
                  fromType                     = fromType,
                  parentElement                = Option(cls),
                  isAccessible                 = isAccessible(cons, ref),
                  isForwardReference           = forwardReference,
                  unresolvedTypeParameters     = withPrevTypeInfo(None)
                )
              }.filter(srr => !accessibility || srr.isAccessible)

            addResults(withAccessibilityCheck)
          }
        case synthetic: ScSyntheticFunction => addResult(resultBuilder(synthetic))
        case pack: PsiPackage               => addResult(resultBuilder(ScPackageImpl(pack)))
        case _                              => addResult(resultBuilder(namedElement))
      }
    }
    true
  }

  override def candidatesS: Set[ScalaResolveResult] =
    if (isDynamic) {
      collectCandidates(
        super.candidatesS.collect {
          case srr if srr.isApplicable() => srr.copy(nameArgForDynamic = nameArgForDynamic)
        }
      )
    } else {
      val superCandidates = super.candidatesS
      collectCandidates(superCandidates)
    }

  private def collectCandidates(input: Set[ScalaResolveResult]): Set[ScalaResolveResult] =
    if (input.isEmpty) input
    else {
      MethodResolveProcessor.candidates(this, input)
    }
}

object MethodResolveProcessor {
  private def updateCandidateWithApplicabilityProblems(
    place:                    PsiElement,
    candidate:                ApplicabilityCandidate,
    checkArgsWithImplicits:   Boolean,
    allArgumentClauses:       Seq[Seq[Expression]],
    currentTypeArgsClause:    Seq[ScTypeArgument],
    currentArgumentsClause:   Option[Seq[Expression]],
    expectedOption:           () => Option[ScType],
    selfConstructorResolve:   Boolean,
    isUnderscore:             Boolean,
    shapesOnly:               Boolean,
    argClauseIdx:             Int,
    isLastClause:             Boolean,
    argumentExpectedTypes:    Map[ScExpression, Option[ScType]],
    recordArgumentPrototypes: Boolean,
    deferredByShape:          Boolean,
    untupledArguments:        Set[ScExpression]
  ): ApplicabilityCandidate = {
    val srr = candidate.resolveResult

    //Apply/update candidates have already went through applicability checks, no need
    //to run them again. Note: only true for scala 2, where overloading resolution only checks the first argument clause,
    //this can lead to incorrect results, in scala 3, e.g. when we have multiple overloaded expanded apply
    //alternatives differing in (n+1)th arg clause.
    val isExpandedApplyOrUpdateCandidate = candidate.shift != 0
    if (isExpandedApplyOrUpdateCandidate && !place.isInScala3File) return candidate

    //An exotic case, where first apply method expansion happens and subsequently
    //*Dynamic method is resolved.
    //This is not entirely correct, but I don't think it is worth implementing fully.
    if (srr.nameArgForDynamic.contains(CommonNames.Apply)) return candidate

    val clauseIdx     = candidate.effectiveClauseIdx(argClauseIdx)
    val effectiveArgs = allArgumentClauses.drop(candidate.shift)

    implicit val projectContext: ProjectContext = srr.element
    implicit val context: Context               = Context(place)

    val problems             = Seq.newBuilder[ApplicabilityProblem]
    val element              = srr.element
    val candidateSubstitutor = srr.substitutor

    // The substitutor of a constructor invoked via a type alias is formulated in terms of the type parameters of the alias
    val typeParamElement = srr.getActualElement match {
      case alias: ScTypeAliasDefinition => alias
      case _                            => element
    }

    val typeParametersForIdx =
      typeParametersForArgClause(
        typeParamElement,
        clauseIdx,
        srr.isExtensionCall,
        srr.exportedInExtension,
        effectiveArgs
      ).getOrElse(Seq.empty)

    val typeParamsSize = typeParametersForIdx.size

    val currentClauseTypeParamsSubst =
      undefinedOrTypeArgsSubstitutor(
        candidateSubstitutor,
        selfConstructorResolve,
        typeParametersForIdx,
        currentTypeArgsClause
      )

    //@TODO: def foo[A](a: A)(b: A); foo(1)("2") is valid scala 3, but not 2.
    //       This is out-of-scope of the interleaved param. clauses ticket,
    //       so I'll just leave it for now.
    val typeParamsFromPrevClauses = candidate.processedTypeParams

    //all type parameters, not directly related to the current invocation clause, the unresolved ones include
    //those of the processor's `prevTypeInfo`, e.g. the uninstantiated type parameters of the qualifier,
    //see `withPrevTypeInfo`
    val previousTypeParams =
      srr.unresolvedTypeParameters.getOrElse(Seq.empty) ++
        typeParamsFromPrevClauses

    val undefSubst = ScSubstitutor.bind(previousTypeParams)(UndefinedType(_))

    val substitutor = currentClauseTypeParamsSubst.followed(undefSubst)

    val allTypeParameters = previousTypeParams ++ typeParametersForIdx

    /**
     * The result type of the candidate, the expected type of the invocation is checked against,
     * `None` if it is not checked against it.
     */
    lazy val resultType: Option[ScType] = element match {
      case ScalaConstructor.in(td: ScTypeDefinition) =>
        Option(substitutor(td.`type`().getOrNothing))
      case Constructor.ofClass(cls) =>
        Option(substitutor(ScalaPsiUtil.constructTypeForPsiClass(cls)((tp, _) => TypeParameterType(tp))))
      case f: ScFunction if !f.isInScala3File && f.paramClauses.clauses.count(!_.isImplicit) > effectiveArgs.size =>
        None //do not check expected types for more than one param clauses
      case f: ScFunction          => Option(substitutor(f.returnType.getOrNothing))
      case f: ScSyntheticFunction => Option(substitutor(f.retType))
      case m: PsiMethod  =>
        Option(m.getReturnType)
          .map(rt => substitutor(rt.toScType()))
          .orElse(Option(Nothing))
      case _ => Option(Nothing)
    }

    def addExpectedTypeProblems(): ApplicabilityCheckResult = {
      if (expectedOption().isEmpty || !isLastClause) {
        val problemsSeq = problems.result()
        return ApplicabilityCheckResult(problemsSeq)
      }

      val expected = expectedOption().get

      val retType: ScType = resultType.getOrElse {
        problems += ExpectedTypeMismatch
        Nothing
      }

      val conformance = retType.typeSystem.conformsInner(expected, retType)
      if (conformance.isLeft && !expected.equiv(api.Unit)) {
        problems += ExpectedTypeMismatch
      }

      ApplicabilityCheckResult(problems.result(), conformance.constraints)
    }

    /**
     * Precondition: [[currentArgumentsClause]] is empty.
     */
    def checkFunctionReference(fun: PsiNamedElement, isPolymorphic: Boolean): ApplicabilityCheckResult = {
      def default(): ApplicabilityCheckResult = {
        val canBeNullaryMethodApplication = {
          //We can only invoke empty-paren methods as parameterless
          // 1. in scala 2 (where it is a compiler warning)
          // 2. if it is a Java method (defined in java or overriding one)
          !fun.isInScala3File ||  // 1.
            fun
              .asOptionOf[ScFunction]
              .forall(
                _.superMethods.exists(
                  !_.is[ScFunction] // 2.
                )
              )
        }

        fun match {
          case fn: ScFunction
            if srr.functionParamClauses.isEmpty ||
              (srr.functionParamClauses.head.parameters.isEmpty && canBeNullaryMethodApplication) ||
              isUnderscore ||
              fn.name == DynamicResolveProcessor.SELECT_DYNAMIC =>
            addExpectedTypeProblems()
          case fun: ScSyntheticFunction
            if fun.paramClauses == Seq() ||
              (fun.paramClauses == Seq(Seq()) && canBeNullaryMethodApplication) ||
              isUnderscore =>
            addExpectedTypeProblems()
          case method: PsiMethod
            if (method.parameters.isEmpty && canBeNullaryMethodApplication) ||
              isUnderscore =>
            addExpectedTypeProblems()
          case _ =>
            problems += MissedParametersClause(null)
            addExpectedTypeProblems()
        }
      }

      def methodTypeWithoutImplicits(tpe: ScType): ScType = tpe match {
        case ScMethodType(inner, _, true) => inner
        case t @ ScMethodType(inner, ps, false) =>
          ScMethodType(methodTypeWithoutImplicits(inner), ps)(using t.elementScope)
        case ScTypePolymorphicType(internalType, tparams) =>
          ScTypePolymorphicType(methodTypeWithoutImplicits(internalType), tparams)
        case t => t
      }

      def checkEtaExpandedReference(fun: PsiNamedElement, pt: ScType): ApplicabilityCheckResult = {
        val maybeMethodType = fun match {
          case m: PsiMethod =>
            m.methodTypeProvider(place.elementScope)
              .polymorphicType(dropExtensionClauses = srr.shouldDropExtensionClauses,
                extensionOwner = srr.exportedInExtension, extensionReceiverApplied = srr.isExtensionCall)
              .toOption
          case fun: ScSyntheticFunction => fun.polymorphicType().toOption
          case _                        => None
        }

        val typeAfterConversions =
          maybeMethodType.map(methodTypeWithoutImplicits).flatMap { tpe =>
            val withUndefParams = tpe match {
              case ptpe: ScTypePolymorphicType =>
                val subst = ScSubstitutor.bind(ptpe.typeParameters)(UndefinedType(_))
                subst(ptpe.internalType.inferValueType)
              case tpe => tpe.inferValueType
            }

            val expr = Expression(withUndefParams, place)

            expr.getTypeAfterImplicitConversion(
              checkImplicits = true,
              isShape        = false,
              Option(pt)
            ).tr.toOption
          }

        val constraints =
          typeAfterConversions.map(tpe =>
            substitutor(tpe).isConservativelyCompatible(pt)
          ).getOrElse(ConstraintsResult.Left)

        constraints match {
          case ConstraintsResult.Left => ApplicabilityCheckResult(ExpectedTypeMismatch)
          case cs: ConstraintSystem   => ApplicabilityCheckResult(problems.result(), cs)
        }
      }

      fun match {
        case _: ScFunction if srr.functionParamClauses.isEmpty =>
          return addExpectedTypeProblems()
        case fun: ScSyntheticFunction if fun.paramClauses.isEmpty =>
          return addExpectedTypeProblems()
        case _ =>
      }

      val functionLikeType = FunctionLikeType(place)

      expectedOption().map {
        case abs: ScAbstractType => abs.simplifyType
        case t                   => t
      } match {
        case Some(pt @ functionLikeType(_, _, paramTpes)) =>
          val doNotEtaExpand = isPolymorphic && paramTpes.exists {
            case FullyAbstractType() => true
            case _                   => false
          }

          if (doNotEtaExpand) default()
          else                checkEtaExpandedReference(fun, pt)
        case _ => default()
      }
    }

    def checkSimpleApplication(): ApplicabilityCheckResult = {
      val typeArgCount         = currentTypeArgsClause.length
      val typeParamCount       = typeParametersForIdx.length
      val isAliasedConstructor = srr.parentElement.exists(_.is[ScTypeAliasDefinition])

      if (!isAliasedConstructor && typeArgCount > 0 && typeArgCount != typeParamCount) {
        if (typeParamCount == 0) problems += DoesNotTakeTypeParameters
        else if (typeParamCount < typeArgCount)
          problems ++= currentTypeArgsClause.drop(typeParamCount).map(ExcessTypeArgument.apply)
        else
          problems ++= typeParametersForIdx
            .drop(typeArgCount)
            .map(MissedTypeParameter.apply)

        addExpectedTypeProblems()
      } else {
        val expectedTypeProblems = addExpectedTypeProblems()

        val expectedTypeSubst =
          expectedTypeProblems.constraints.substitutionBounds(canThrowSCE = false)

        val substitutorWithExpected =
          expectedTypeSubst.fold(substitutor)(bounds => substitutor.followed(bounds.substitutor))

        val argsApplicability =
          Compatibility.compatible(
            srr,
            substitutorWithExpected,
            effectiveArgs,
            checkArgsWithImplicits,
            shapesOnly,
            place,
            clauseIdx,
            argumentExpectedTypes,
            deferredByShape,
            untupledArguments
          )

        problems ++= argsApplicability.problems
        argsApplicability.copy(problems = problems.result())
      }
    }

    def correctTypeArgsSupplied(tparamsLength: Int): Boolean =
      currentTypeArgsClause.isEmpty ||
        currentTypeArgsClause.length == tparamsLength ||
        currentTypeArgsClause.forall(_.isNamed)

    val result = element match {
      //objects
      case obj: ScObject =>
        if (currentArgumentsClause.isEmpty) {
          expectedOption().map(_.removeAbstracts) match {
            case Some(FunctionType(_, _)) => problems += ExpectedTypeMismatch
            case Some(tp: ScType) if obj.isSAMEnabled =>
              SAMUtil.SAMToFunctionType(tp, obj) match {
                case Some(FunctionType(_, _)) => problems += ExpectedTypeMismatch
                case _                        => ()
              }
            case _ =>
          }
        } else {
          problems += DoesNotTakeParameters
        }
        ApplicabilityCheckResult(problems.result())
      case _: PsiClass    => ApplicabilityCheckResult(problems.result())
      case _: ScTypeAlias => ApplicabilityCheckResult(problems.result())
      case f: ScMethodLike if hasMalformedSignature(f) =>
        problems += MalformedDefinition(f.name)
        ApplicabilityCheckResult(problems.result())
      //application to implicit arguments only
      case _: ScFunction if
        correctTypeArgsSupplied(typeParamsSize) &&
          srr.functionParamClauses.forall(_.isImplicit) &&
          currentArgumentsClause.isEmpty =>
        addExpectedTypeProblems()
      //eta-expansion
      case (fun: ScTypeParametersOwner) & (_: PsiNamedElement)
        if correctTypeArgsSupplied(typeParamsSize) && currentArgumentsClause.isEmpty =>
        checkFunctionReference(fun, typeParamsSize != 0)
      case (fun: PsiTypeParameterListOwner) & (_: PsiNamedElement)
        if correctTypeArgsSupplied(typeParamsSize) && currentArgumentsClause.isEmpty =>
        checkFunctionReference(fun, typeParamsSize != 0)
      //simple application including empty application
      case _: (ScTypeParametersOwner & PsiNamedElement)     => checkSimpleApplication()
      case _: (PsiTypeParameterListOwner & PsiNamedElement) => checkSimpleApplication()
      case _ =>
        if (currentTypeArgsClause.nonEmpty) problems += DoesNotTakeTypeParameters
        if (currentArgumentsClause.nonEmpty) problems += DoesNotTakeParameters
        addExpectedTypeProblems()
    }

    val applicabilityCheckResult =
      if (result.problems.forall(_ == ExpectedTypeMismatch)) {
        val maybeResult = result.constraints match {
          case undefined @ ConstraintSystem(newSubstitutor) =>
            val typeParamIds = allTypeParameters.map(_.typeParamId).toSet

            var uSubst = undefined
            for (typeParam @ TypeParameter(tParam, _, lowerType, upperType) <- allTypeParameters) {
              val typeParamId = tParam.typeParamId

              if (currentTypeArgsClause.nonEmpty &&
                currentClauseTypeParamsSubst.isApplicableToTypeParam(typeParamId)) {
                val typeParamValue = currentClauseTypeParamsSubst(TypeParameterType(typeParam))
                uSubst = uSubst
                  .withLower(typeParam, typeParamValue)
                  .withUpper(typeParam, typeParamValue)
              }

              if (!lowerType.isNothing) {
                candidateSubstitutor(newSubstitutor(lowerType)) match {
                  case lower if !lower.hasRecursiveTypeParameters(typeParamIds) =>
                    uSubst = uSubst.withLower(typeParam, lower)
                      .withTypeParamId(typeParamId)
                  case _ =>
                }
              }

              if (!upperType.isAny) {
                candidateSubstitutor(newSubstitutor(upperType)) match {
                  case upper if !upper.hasRecursiveTypeParameters(typeParamIds) =>
                    uSubst = uSubst.withUpper(typeParam, upper)
                      .withTypeParamId(typeParamId)
                  case _ =>
                }
              }
            }

            uSubst match {
              case ConstraintSystem(_) => Some(result)
              case _                   => None
            }
          case _ => None
        }

        maybeResult.getOrElse {
          result.copy(problems = Seq(WrongTypeParameterInferred))
        }
      } else result


    val newConstraints = applicabilityCheckResult.constraints

    val typeArgsSubst =
      if (currentTypeArgsClause.nonEmpty && shapesOnly) // shapesOnly check helps avoid adding it twice unnecessarily
        currentClauseTypeParamsSubst
      else
        ScSubstitutor.empty

    val updatedSrr = srr.copy(
      problems                 = applicabilityCheckResult.problems,
      subst                    = srr.substitutor.followed(typeArgsSubst),
      applicabilityConstraints = srr.applicabilityConstraints + newConstraints
    )

    //avoid adding type parameters during the initial shape check
    val processedTypeParameters =
      if (shapesOnly) Seq.empty
      else            typeParametersForIdx

    /**
     * The types of the parameters the arguments correspond to, where the type parameters still to be inferred
     * are replaced by their prototypes, inferred from the expected type of the invocation, just like local type
     * inference does, see `ScTypePolymorphicType.argsProtoTypeSubst`.
     *
     * Unlike the parameter types the arguments are checked against, where the type parameters are replaced by
     * the solution of the constraints from the expected type, the prototypes keep the bounds of the type parameters.
     */
    def argumentPrototypes(matched: Seq[MatchedParameter]): Map[ScExpression, ScType] = {
      def isSequenceArg(expr: ScExpression): Boolean = expr match {
        case typed: ScTypedExpression => typed.isSequenceArg
        case _                        => false
      }

      val withParameterTypes = matched.collect {
        case MatchedParameter(parameter, argument, _, _) if argument != null && !isSequenceArg(argument) =>
          // the type of the parameter, before the constraints from the expected type are solved
          val undefinedType = parameter.paramInCode.map(Compatibility.toParameter(_, substitutor).paramType)
          (argument, parameter, undefinedType)
      }

      val undefinedTypes = withParameterTypes.flatMap(_._3)

      def withTypeParameterTypes(tpe: ScType): ScType = tpe.updateLeaves {
        case UndefinedType(typeParameter, _) => TypeParameterType(typeParameter)
      }

      lazy val prototypesSubst: ScSubstitutor = {
        val expected =
          if (!isLastClause || resultType.isEmpty) None
          else expectedOption().map {
            case ContextFunctionType(ret, _) => ret
            case other                       => other
          }

        val methodType = ScMethodType(
          withTypeParameterTypes(resultType.getOrElse(Nothing)),
          undefinedTypes.zipWithIndex.map {
            case (tpe, idx) => Parameter(withTypeParameterTypes(tpe), isRepeated = false, index = idx)
          }
        )(using place.elementScope)

        ScTypePolymorphicType(methodType, allTypeParameters).argsProtoTypeSubst(expected)
      }

      withParameterTypes.map {
        case (argument, _, Some(undefinedType)) =>
          argument -> prototypesSubst(withTypeParameterTypes(undefinedType))
        case (argument, parameter, None) =>
          // e.g. a parameter of a synthetic or a Java method
          argument -> withAbstractTypeParameters(parameter.paramType)
      }.toMap
    }

    // the shape of a function literal with several parameters is the type of a function with as many parameters
    def functionLiteralParameterTypes(matched: Seq[MatchedParameter]): Map[ScExpression, ScType] =
      matched.collect {
        case MatchedParameter(parameter, argument, FunctionType(_, shapeParameters), _)
          if argument != null && shapeParameters.size > 1 =>
          argument -> parameter.paramType
      }.toMap

    val checkedCandidate = candidate.copy(
      resolveResult                 = updatedSrr,
      processedTypeParams           = candidate.processedTypeParams ++ processedTypeParameters, //add type params corresponding to the current clause
      usesDefaultParameterValue     = applicabilityCheckResult.defaultParameterUsed,
      usesSAMAdaptation             = applicabilityCheckResult.matched.exists(_.samAdapted),
      argumentPrototypes            =
        if (recordArgumentPrototypes) argumentPrototypes(applicabilityCheckResult.matched)
        else                          Map.empty,
      functionLiteralParameterTypes =
        if (shapesOnly) functionLiteralParameterTypes(applicabilityCheckResult.matched)
        else            Map.empty
    )

    checkedCandidate
  }

  private[lang] def typeParametersForArgClause(
    element:             PsiElement,
    argClauseIdx:        Int,
    isExtension:         Boolean,
    exportedInExtension: Option[ScExtension],
    argClauses:          Seq[Seq[Expression]] = Seq.empty
  ): Option[Seq[TypeParameter]] = {
    @tailrec
    def byArgClauseIndex(
      clauses:             Seq[ScSignatureClause],
      targetArgClauseIdx:  Int,
      currentArgClauseIdx: Int
    ): Option[Seq[TypeParameter]] =
      clauses match {
        case Seq() => None
        case ScSignatureClause.TypeClause(clause) +: _ if currentArgClauseIdx == targetArgClauseIdx =>
          Option(
            clause.typeParameters.map(TypeParameter(_))
          )
        case ScSignatureClause.TypeClause(_) +: tail =>
          byArgClauseIndex(tail, targetArgClauseIdx, currentArgClauseIdx)
        case ScSignatureClause.TermClause(clause) +: tail =>
          val explicitArgs = argClauses.lift(currentArgClauseIdx)

          val omittedUsingClause = clause.hasUsingKeyword &&
            !explicitArgs.exists(Compatibility.isExplicitUsingArgClause)

          if (omittedUsingClause)
            byArgClauseIndex(tail, targetArgClauseIdx, currentArgClauseIdx)
          else if (currentArgClauseIdx >= targetArgClauseIdx)
            None
          else
            byArgClauseIndex(tail, targetArgClauseIdx, currentArgClauseIdx + 1)
      }

    element match {
      case alias: ScTypeAliasDefinition =>
        Option.when(argClauseIdx == 0)(
          alias.typeParameters.map(TypeParameter(_))
        )
      case ScalaConstructor.in(td) =>
        Option.when(argClauseIdx == 0)(
          td.getTypeParameters.instantiate
        )
      case cons @ Constructor.ofClass(cls) =>
        Option.when(argClauseIdx == 0)(
          (cls.getTypeParameters ++ cons.getTypeParameters).instantiate
        )
      case fun: ScFunction =>
        val extensionTypeParameters =
          if (!isExtension)
            exportedInExtension
              .orElse(fun.extensionMethodOwner)
              .toSeq
              .flatMap(_.typeParameters.map(TypeParameter(_)))
          else
            Seq.empty

        val clauseTypeParameters =
          if (extensionTypeParameters.nonEmpty) {
            if (argClauseIdx == 0) extensionTypeParameters
            else
              byArgClauseIndex(fun.signatureClauses, argClauseIdx - 1, 0).getOrElse(Seq.empty)
          } else {
            val allClauses =
              if (isExtension) {
                val (extensionClauses, methodClauses) =
                  fun.effectiveSignatureClausesWithExtension(exportedInExtension, dropExtensionReceiver = true)
                extensionClauses ++ methodClauses
              } else fun.signatureClauses

            byArgClauseIndex(allClauses, argClauseIdx, 0).getOrElse(Seq.empty)
          }

        Option(clauseTypeParameters)
      case owner: PsiTypeParameterListOwner =>
        Option.when(argClauseIdx == 0)(
          owner.getTypeParameters.instantiate
        )
      case syn: ScSyntheticFunction => Option.when(argClauseIdx == 0)(syn.typeParameters.map(TypeParameter(_)))
      case _ => None
    }
  }

  private def undefinedOrTypeArgsSubstitutor(
    subst:                  ScSubstitutor,
    selfConstructorResolve: Boolean,
    typeParameters:         Seq[TypeParameter],
    typeArgs:               Seq[ScTypeArgument],
  ): ScSubstitutor = {
    if (selfConstructorResolve) return ScSubstitutor.empty

    val hasNamedTypeArgs = typeArgs.exists(_.isNamed)

    val follower =
      if (typeArgs.nonEmpty && typeParameters.length == typeArgs.length)
        ScSubstitutor.bind(typeParameters, typeArgs)
      else if (hasNamedTypeArgs) {
        //case where only some of the type arguments are provided
        val names             = typeArgs.flatMap(_.name)
        val targsSubst        = ScSubstitutor.bind(typeParameters, typeArgs)
        val missingTypeParams = typeParameters.filterNot(tp => names.contains(tp.name))
        val undefinedSubst    = ScSubstitutor.bind(missingTypeParams)(UndefinedType(_))
        targsSubst.followed(undefinedSubst)
      } else
        ScSubstitutor.bind(typeParameters)(UndefinedType(_))

    subst.followed(follower)
  }

  private def candidates(
    proc:  MethodResolveProcessor,
    input: Set[ScalaResolveResult],
  ): Set[ScalaResolveResult] = {
    import proc.{candidates as _, *}
    val argumentClauses = invocationClauses.collect { case InvocationClause(_, Some(args)) => args }
    val maxArgClauseIdx = invocationClauses.size - 1

    // Each candidate carries an arg clause shift: 0 for direct candidates,
    // expansionClauseIdx for apply-expanded ones. At global clauseIdx, a candidate
    // with shift s is checked at effective index (clauseIdx - s) using argumentClauses.drop(s).
    def candidatesForArgClause(
      prevResults:      Set[ApplicabilityCandidate],
      clauseIdx:        Int,
      withExpectedType: Boolean
    ): Set[ApplicabilityCandidate] = {

      // Step 1: Expand candidates in a single pass.
      //   clauseIdx == 0: expandApplyOrUpdateMethod (handles apply/update expansion)
      //   clauseIdx > 0, exhausted at effective index, Scala 3: expandApplyForReturnType
      //   otherwise: pass through
      val allExpanded: Set[ApplicabilityCandidate] =
        if (clauseIdx == 0)
          prevResults.flatMap(
            expandApplyOrUpdateMethod(_, proc)
          )
        else
          prevResults.flatMap { cand =>
            val r     = cand.resolveResult
            val shift = cand.shift
            //Try expanding apply methods if either
            //1. The candidate has no more parameter clauses and arg clause is being processed at the current iteration
            //2. The candidate has no more type parameter clauses and type arg clause is being processed at the current iteration
            val exhaustedParameterClauses = Compatibility.correspondingParamClause(
              r.functionParamClauses,
              argumentClauses.drop(shift),
              clauseIdx - shift
            ).isEmpty // 1.

            val exhaustedTypeParameterClauses = {
              val typeParamsForArgClause =
                typeParametersForArgClause(
                  r.element,
                  clauseIdx - shift,
                  r.isExtensionCall,
                  r.exportedInExtension,
                  argumentClauses.drop(shift)
                ).getOrElse(Seq.empty)

              typeParamsForArgClause.isEmpty && typeArgsForArgClause(clauseIdx - shift).nonEmpty // 2.
            }

            if (useScala3OverloadingRules && (exhaustedTypeParameterClauses || exhaustedParameterClauses))
              expandApplyForReturnType(
                cand,
                proc,
                clauseIdx,
                exhaustedTypeParameterClauses
              ).map(
                _.copy(shift = clauseIdx)
              )
            else Set(cand)
          }

      // Step 2: Shape check all candidates (grouped by shift for correct arg indexing)
      def shapeCheck(untupledArguments: Set[ScExpression]): Set[ApplicabilityCandidate] =
        checkResultsApplicability(
          proc,
          allExpanded,
          checkWithImplicits    = false,
          useExpectedType       = withExpectedType,
          args                  = argumentClauses,
          argClauseIdx          = clauseIdx,
          shapesOnly            = true,
          untupledArguments     = untupledArguments
        )

      // the function literals untupled by the parameter types of all the candidates are checked by their new shapes
      val (shapeChecked, untupledArguments) = {
        val checked  = shapeCheck(Set.empty)
        val untupled = untupledFunctionLiterals(checked)(using Context(ref))

        if (untupled.isEmpty) (checked, untupled)
        else                  (shapeCheck(untupled), untupled)
      }

      // In Scala 3 the alternatives are narrowed by the number of the arguments first, so the only candidate taking
      // as many arguments is chosen regardless of the shapes of the arguments, e.g. a function literal, which
      // a context function is expected for, see `narrowBySize` in `dotty.tools.dotc.typer.Applications`
      val takingArguments =
        if (useScala3OverloadingRules) shapeChecked.filterNot(_.resolveResult.problems.exists(isArityProblem))
        else                           Set.empty

      val narrowedByShape =
        if (takingArguments.size == 1) takingArguments
        else                           shapeChecked.filter(_.isApplicable(withExpectedType = withExpectedType))

      // Step 3: Full applicability check (grouped by shift)
      val checkedResults =
        if (isShapeResolve) {
          if (narrowedByShape.nonEmpty) narrowedByShape
          else                          shapeChecked
        } else {
          // The shape-checked candidates carry the substitution of the explicit type arguments of the clause,
          // which is only added by the shape check, see updateCandidateWithApplicabilityProblems
          val preselected =
            if (narrowedByShape.isEmpty) shapeChecked
            else                         narrowedByShape

          val argExpectedTypes = argumentExpectedTypes(preselected)

          candidates(
            proc,
            preselected,
            argumentClauses,
            clauseIdx,
            useExpectedType       = withExpectedType,
            argumentExpectedTypes = argExpectedTypes,
            untupledArguments     = untupledArguments
          )
        }

      val applicable   = checkedResults.filter(_.isApplicable(withExpectedType = withExpectedType))
      val isLastClause = clauseIdx == Math.max(maxArgClauseIdx, 0) || !useScala3OverloadingRules

      if (applicable.isEmpty) {
        //Overloading resolution is tried twice, first with expected type (for the whole call), then
        //if no applicable alternatives are found without the expected type.
        //Only tried when processing the last (in scala 2 the only) argument clause, since
        //there is no point in checking expected type conformance on every iteration.
        if (withExpectedType && isLastClause) {
          val withoutExpected           = candidatesForArgClause(prevResults, clauseIdx, withExpectedType = false)
          val applicableWithoutExpected = withoutExpected.filter(_.isApplicable())

          /**
           * If we can't get an applicable resolve result even w/o an expected type,
           * return mapped (with expected type), because it's more intuitive, when displaying errors to user.
           */
          if (applicableWithoutExpected.isEmpty) checkedResults
          else                                   applicableWithoutExpected
        } else checkedResults
      } else if (useScala3OverloadingRules && applicable.size > 1) {
        val scala3Results = if (clauseIdx < maxArgClauseIdx) {
          applicable.foreach(_.resetTypeArgsFlag())
          candidatesForArgClause(applicable, clauseIdx + 1, withExpectedType)
        } else {
          //prefer candidates that do not need eta-expansion
          val noEtaExpansion =
            applicable.filterNot(needsEtaExpansion(_, argumentClauses, maxArgClauseIdx))

          if (noEtaExpansion.nonEmpty) noEtaExpansion
          else                         applicable
        }
        // There might be multiple equivalent top-level methods from different JARs, SCL-26165
        val areApplicableTopLevelMethodsInDifferentFiles = {
          val elements = scala3Results.map(_.resolveResult.element)
          elements.forall { case f: ScFunctionDefinition => f.isTopLevel; case _ => false } &&
            elements.map(_.containingFile).size == elements.size // In different files
        }
        if (areApplicableTopLevelMethodsInDifferentFiles) scala3Results.take(1) else scala3Results
      } else applicable
    }

    val applicabilityCandidates = input.map(ApplicabilityCandidate(_))
    val results                 = candidatesForArgClause(applicabilityCandidates, 0, withExpectedType = true)

    results.map(_.resolveResult)
  }

  //Checks if there's (at least) one more non-implicit argument clause ahead.
  private def needsEtaExpansion(
    cand:            ApplicabilityCandidate,
    argumentClauses: Seq[Seq[Expression]],
    maxClauseIdx:    Int
  ): Boolean =
    Compatibility.correspondingParamClause(
      cand.resolveResult.functionParamClauses,
      argumentClauses.drop(cand.shift) ++ Seq(Seq.empty),
      maxClauseIdx + 1 - cand.shift
    ).exists(!_.isImplicit)

  private def isArityProblem(problem: ApplicabilityProblem): Boolean = problem match {
    case DoesNotTakeParameters | _: ExcessArgument | _: MissedValueParameter | _: MissedParametersClause => true
    case _                                                                                            => false
  }

  /**
   * Parameter untupling in Scala 3: a function literal with n > 1 parameters is untupled to a function of a single
   * tuple parameter, if none of the alternatives expects a function with n parameters for it, but some of them expect
   * a function it can be untupled to, e.g. `(a, b) => a + b` in `foo((a, b) => a + b)` with
   * `def foo(f: ((Int, Int)) => Int)` and `def foo(u: Unit)`.
   *
   * Unlike the type of a function literal, which is untupled, if it is typed against a function of a tuple parameter,
   * see [[ScExpression.isUntupledTo]], the shape of a function literal is untupled for all the alternatives at once.
   *
   * @see `dotty.tools.dotc.typer.Applications.normArg`
   */
  private def untupledFunctionLiterals(
    shapeCandidates: Set[ApplicabilityCandidate]
  )(implicit context: Context): Set[ScExpression] = {
    val parameterTypesByLiteral =
      shapeCandidates.toSeq
        .flatMap(_.functionLiteralParameterTypes)
        .groupMap(_._1)(_._2)

    def isUntupled(literal: ScExpression, parameterTypes: Seq[ScType]): Boolean = {
      val arity = ScalaPsiUtil.isAnonymousExpression(literal)._1

      def isFunctionOfSameArity(tpe: ScType): Boolean = tpe.removeAliasDefinitions() match {
        case FunctionType(_, parameters)        => parameters.size == arity
        case ContextFunctionType(_, parameters) => parameters.size == arity
        case _                                  => false
      }

      !parameterTypes.exists(isFunctionOfSameArity) &&
        parameterTypes.exists(ScExpression.isUntupledTo(literal, _))
    }

    parameterTypesByLiteral.collect {
      case (literal, parameterTypes) if isUntupled(literal, parameterTypes) => literal
    }.toSet
  }

  /**
   * The expected types of the arguments of the invocation, which are derived from the types of the parameters,
   * the arguments correspond to, of all the alternatives applicable to the shapes of the arguments
   * (just like [[ExpectedTypes.expectedExprTypes]] derives the expected type of an argument from its context).
   *
   * Each argument is typed against its expected type, while it is adapted to the type of the corresponding parameter
   * of each of the alternatives, see [[Compatibility.checkMethodApplicability]].
   * In particular, an argument of an overloaded method has no expected type, unless it is a function literal
   * and the alternatives agree on its parameter types, see SLS 6.26.3.
   */
  private def argumentExpectedTypes(
    shapeCandidates: Set[ApplicabilityCandidate]
  ): Map[ScExpression, Option[ScType]] = {
    val parameterTypesByArgument =
      shapeCandidates.toSeq
        .flatMap(_.argumentPrototypes)
        .groupMap(_._1)(_._2)

    parameterTypesByArgument.map {
      case (argument, parameterTypes) =>
        argument ->
          ExpectedTypes
            .instance()
            .expectedTypeFromAlternatives(
              argument,
              parameterTypes.distinct
            )
    }
  }

  /**
   * The types of the parameters of a candidate still refer to its undetermined type parameters,
   * as [[UndefinedType]]s, which are replaced by [[ScAbstractType]]s in an expected type, see
   * [[ScTypePolymorphicType.abstractTypeSubstitutor]].
   */
  private def withAbstractTypeParameters(tpe: ScType): ScType = {
    import tpe.projectContext

    def referencesTypeParameters(bound: ScType): Boolean = bound.subtypeExists {
      case _: TypeParameterType | _: UndefinedType => true
      case _                                       => false
    }

    tpe.updateLeaves {
      case UndefinedType(typeParameter, _) =>
        val lower = typeParameter.lowerType
        val upper = typeParameter.upperType

        ScAbstractType(
          typeParameter,
          if (referencesTypeParameters(lower)) Nothing else lower,
          if (referencesTypeParameters(upper)) Any else upper
        )
    }
  }

  private def candidates(
    proc:                  MethodResolveProcessor,
    preselected:           Set[ApplicabilityCandidate],
    argumentClauses:       Seq[Seq[Expression]],
    clauseIdx:             Int,
    useExpectedType:       Boolean,
    argumentExpectedTypes: Map[ScExpression, Option[ScType]],
    untupledArguments:     Set[ScExpression]
  ): Set[ApplicabilityCandidate] = {
    import proc.*

    def applicableResults(cands: Set[ApplicabilityCandidate]): Set[ApplicabilityCandidate] =
      cands.collect { case cand if cand.isApplicable(withExpectedType = useExpectedType) => cand }

    var mapped = checkResultsApplicability(
      proc,
      preselected,
      checkWithImplicits    = false,
      useExpectedType       = useExpectedType,
      args                  = argumentClauses,
      argClauseIdx          = clauseIdx,
      argumentExpectedTypes = argumentExpectedTypes,
      untupledArguments     = untupledArguments
    )

    var filtered = applicableResults(mapped)

    if (filtered.isEmpty && !noImplicitsForArgs) {
      /**
       * Allow implicit conversions, when typing argument expressions.
       */
      mapped = checkResultsApplicability(
        proc,
        preselected,
        checkWithImplicits    = true,
        useExpectedType       = useExpectedType,
        args                  = argumentClauses,
        argClauseIdx          = clauseIdx,
        argumentExpectedTypes = argumentExpectedTypes,
        untupledArguments     = untupledArguments
      )

      filtered = applicableResults(mapped)
    }

    /**
     * Remove default parameters alternatives (in Scala 2 only)
     */
    if (filtered.size > 1 && !isShapeResolve && !useScala3OverloadingRules)
      filtered = filtered.filterNot(_.usesDefaultParameterValue)

    /**
     * SCL-24823: Prefer alternatives applicable without SAM adaptation.
     * If some overloads are directly applicable and others only via SAM,
     * the directly applicable ones win.
     */
    if (filtered.size > 1 && !isShapeResolve) {
      val nonSAM = filtered.filterNot(_.usesSAMAdaptation)
      if (nonSAM.nonEmpty) filtered = nonSAM
    }

    // auto-tupling types the arguments (see ScalaPsiUtil.tupled), so it isn't tried, if some of them are only
    // checked by their shapes, which may be typed only after the invoked method is resolved, see ResolveMode.Narrow
    def checksSomeArgumentByShape: Boolean = argumentClauses.head.exists {
      case Expression(argument) => checksByShape(argument)
      case _                    => false
    }

    if (
      filtered.isEmpty &&
        !useExpectedType &&
        enableTupling &&
        argumentClauses.nonEmpty &&
        !checksSomeArgumentByShape
    ) {
      /**
       * If everything else failed, try auto-tupling
       */
      val argsTupled = ScalaPsiUtil.tupled(argumentClauses.head, ref)

      if (argsTupled.nonEmpty) {
        val candsWithTupledArgs =
          checkResultsApplicability(
            proc,
            preselected,
            checkWithImplicits = true,
            useExpectedType    = false,
            args               = argsTupled.toList,
            argClauseIdx       = clauseIdx
          ).map(cand =>
            cand.copy(
              resolveResult = cand.resolveResult.copy(tuplingUsed = true), //@TODO: remove
              usesAutoTupling = true
            )
          )

        filtered = candsWithTupledArgs.filter(_.isApplicable())
      }
    }

    if (filtered.isEmpty) mapped
    else {
      val valueArgClauseAtIdx = argumentClauses.lift(clauseIdx) //beware, this can be empty, e.g. def foo(a: Int)[B]: Int = 123, clauseIdx := 1
      val len                 = valueArgClauseAtIdx.fold(0)(_.length)

      if (filtered.size == 1)     filtered
      else {

        // If there are still multiple results, try to select...
        // - the most specific normal methods first
        // - then the most specific extension methods
        // - and lastly, the most specific methods from implicit conversions
        // If none of these yields an unambiguous result, return all results
        val normalMethods    = Set.newBuilder[ApplicabilityCandidate]
        val extensionMethods = Set.newBuilder[ApplicabilityCandidate]
        val implicitMethods  = Set.newBuilder[ApplicabilityCandidate]

        for (cand <- filtered) {
          val rr = cand.resolveResult
          // Extensions from givens have the same precedence as methods from implicit conversions
          if (rr.implicitConversion.isDefined || rr.isExtensionFromGiven) implicitMethods  += cand
          else if (rr.isExtensionCall)                                    extensionMethods += cand
          else                                                            normalMethods    += cand
        }

        val mostSpecificUtil = MostSpecificUtil(ref, len)

        def selectMostSpecificOr(
          candidates:              Set[ApplicabilityCandidate],
          orElse:                  =>Set[ApplicabilityCandidate],
          isForImplicitResolution: Boolean
        ): Set[ApplicabilityCandidate] =
          if (candidates.sizeIs == 1) candidates
          else {
            val candidatesWithRespectiveParamClause =
              candidates.map { cand =>
                val srr = cand.resolveResult

                val paramClause =
                  Compatibility.correspondingParamClause(
                    srr.functionParamClauses,
                    argumentClauses.drop(cand.shift),
                    cand.effectiveClauseIdx(clauseIdx)
                  )

                (srr, paramClause)
              }

            mostSpecificUtil.mostSpecificForParameterClause(
              candidatesWithRespectiveParamClause,
              isForImplicitResolution
            ) match {
              case Some(rr) =>
                val correspondingCandidate = candidates.find(_.resolveResult == rr)
                correspondingCandidate.toSet
              case None => orElse
            }
          }

        selectMostSpecificOr(
          normalMethods.result(),
          selectMostSpecificOr(
            extensionMethods.result(),
            selectMostSpecificOr(
              implicitMethods.result(),
              filtered,
              isForImplicitResolution = true
            ),
            isForImplicitResolution = true
          ),
          isForImplicitResolution = false
        )
      }
    }
  }

  private def callContextForClauseIdx(
    ref:                       PsiElement,
    clauseIdx:                 Int,
    exhaustedTypeParamClauses: Boolean
  ): PsiElement = {

    @tailrec
    def traverse(ctx: PsiElement, remaining: Int): PsiElement = {
      if (remaining <= 0) {
        ctx match {
          case gen: ScGenericCall if exhaustedTypeParamClauses => gen.referencedExpr
          case other                                           => other
        }
      } else ctx.getContext match {
        case null =>
          ctx
        case (_: ScGenericCall) contextChildOf (inv: MethodInvocation) => traverse(inv, remaining - 1)
        case gen: ScGenericCall                                        => traverse(gen, remaining - 1)
        case inv: MethodInvocation                                     => traverse(inv, remaining - 1)
        case other                                                     => traverse(other.getContext, remaining)
      }
    }

    traverse(ref, clauseIdx)
  }

  private def expandApplyForReturnType(
    cand:                      ApplicabilityCandidate,
    proc:                      MethodResolveProcessor,
    clauseIdx:                 Int,
    exhaustedTypeParamClauses: Boolean
  ): Set[ApplicabilityCandidate] = {
    import proc.*
    val initialRR = cand.resolveResult

    implicit val projectContext: ProjectContext = initialRR.element
    implicit val context: Context               = Context(ref)

    // The return type is only known once the type parameters of the previous clauses are
    // instantiated, which is why the inferred type arguments are widened here.
    val constraintsSubst = initialRR.applicabilityConstraints.instantiationSubstOrEmpty
    val subst            = initialRR.substitutor.followed(constraintsSubst)

    val returnType = initialRR.element match {
      case m: PsiMethod => Option(m.getReturnType).map(_.toScType()).map(subst)
      case _            => None
    }

    returnType.map { tp =>
      val callCtx = callContextForClauseIdx(ref, clauseIdx, exhaustedTypeParamClauses)

      val applyCandidates =
        callCtx.resolveApplyOrUpdateMethod(
          callCtx,
          tp,
          mode          = resolveMode,
          withImplicits = false
        )

      applyCandidates.collect {
        case applyRR if !proc.checkAccessibility || isAccessible(applyRR.element, ref) =>
          val topLevelApply = applyRR.mostInnerResolveResult

          cand.copy(
            resolveResult = topLevelApply.copy(
              innerResolveResult       = Option(initialRR),
              parentElement            = initialRR.element.toOption,
              importsUsed              = initialRR.importsUsed,
              unresolvedTypeParameters = initialRR.unresolvedTypeParameters
            ),
            stripTypeArgs = !exhaustedTypeParamClauses
          )
      }.toSet
    }.getOrElse(Set.empty)
  }

  /**
   * This method is only called, when processing candidate expansion at the first parameter clause.
   * See also: [[expandApplyForReturnType()]].
   */
  private def expandApplyOrUpdateMethod(
    cand: ApplicabilityCandidate,
    proc: MethodResolveProcessor
  ): Set[ApplicabilityCandidate] = {
    import proc.*
    val noExpansion        = Set(cand)
    val r                  = cand.resolveResult
    val typeArgs           = typeArgsForArgClause(0)
    val args               = valueArgsForArgClause(0)
    val typeParams         = typeParametersForArgClause(r.element, 0, r.isExtensionCall, r.exportedInExtension, args.toSeq).getOrElse(Seq.empty)
    val typeArgsSubst      = ScSubstitutor.bind(typeParams, typeArgs)
    val subst              = r.substitutor.followed(typeArgsSubst)
    val mismatchedTypeArgs = typeParams.isEmpty && typeArgs.nonEmpty

    def applyOrUpdateMethodsFor(tp: ScType): Set[ApplicabilityCandidate] = {
      val cleanTypeArguments = typeParams.nonEmpty

      val curriedTypeParams  =
        if (typeParams.nonEmpty && typeArgs.isEmpty) typeParams
        else                                         Seq.empty

      val callContext = ref.getContext match {
        case _: MethodInvocation => ref.toOption
        case gen: ScGenericCall =>
          if (typeParams.nonEmpty) gen.toOption // foo[A](123) = foo[A].apply(123) case
          else                     ref.toOption //             = foo.apply[A](123) case
        case paren: ScParenthesisedExpr => paren.toOption
        case _                          => None
      }

      val substituted = subst(tp)

      val applyCandidates = callContext.toArray.flatMap(e =>
        e.resolveApplyOrUpdateMethod(
          e,
          substituted,
          mode          = resolveMode,
          withImplicits = false
        )
      )

      // the processor of the apply method adds the type parameters of the polymorphic `substituted` to the unresolved
      // ones (see `ApplyOrUpdateInvocation`), which are the curried type parameters here, unless given explicitly
      val polymorphicTypeParamIds = substituted match {
        case ScTypePolymorphicType(_, typeParameters) => typeParameters.map(_.typeParamId).toSet
        case _                                        => Set.empty[Long]
      }

      if (applyCandidates.isEmpty)
        noExpansion
      else
        applyCandidates.view.collect {
          case rr if !proc.checkAccessibility || isAccessible(rr.element, ref) =>
            val fromApplyMethod =
              rr.unresolvedTypeParameters
                .map(_.filterNot(tp => polymorphicTypeParamIds.contains(tp.typeParamId)))
                .filter(_.nonEmpty)

            val unresolvedTypeParameters = proc.withPrevTypeInfo(
              if (curriedTypeParams.nonEmpty) Option(fromApplyMethod.fold(curriedTypeParams)(_ ++ curriedTypeParams))
              else                            fromApplyMethod
            )

            cand.copy(
              resolveResult = rr.copy(
                innerResolveResult       = Option(r),
                parentElement            = r.element.toOption,
                importsUsed              = r.importsUsed,
                unresolvedTypeParameters = unresolvedTypeParameters
              ),
              stripTypeArgs = cleanTypeArguments
            )
        }.toSet
    }

    if (args.isEmpty && typeArgs.isEmpty || r.name == CommonNames.Apply)
      noExpansion
    else {
      val hasParams = r.elementHasParameters || r.element.asOptionOf[ScFunction].exists(_.hasEmptyParenSuperMethod)

      r.element match {
        case synthetic: ScSyntheticFunction =>
          if (!hasParams && (args.nonEmpty || mismatchedTypeArgs))
            applyOrUpdateMethodsFor(synthetic.polymorphicType())
          else
            noExpansion
        case f: PsiMethod =>
          if (!hasParams && (args.nonEmpty || mismatchedTypeArgs))
            applyOrUpdateMethodsFor(
              f.methodTypeProvider(proc.ref.elementScope)
               .polymorphicType(dropExtensionClauses = r.shouldDropExtensionClauses,
                 extensionOwner = r.exportedInExtension, extensionReceiverApplied = r.isExtensionCall)
            )
          else
            noExpansion
        case b: ScTypedDefinition =>
          val tpe =
            if (b.isStable)
              r.fromType match {
                case Some(tp) => ScProjectionType(tp, b).toOption
                case None     => ScDesignatorType(b).toOption
              }
            else b.`type`().toOption

          tpe.map(applyOrUpdateMethodsFor).getOrElse(noExpansion)
        case b: PsiField => // See SCL-3055
          applyOrUpdateMethodsFor(b.getType.toScType())
        case _ => noExpansion
      }
    }
  }

  private def checkResultsApplicability(
    proc:                  MethodResolveProcessor,
    expandedInput:         Set[ApplicabilityCandidate],
    checkWithImplicits:    Boolean,
    useExpectedType:       Boolean,
    args:                  Seq[Seq[Expression]],
    argClauseIdx:          Int,
    shapesOnly:            Boolean                           = false,
    argumentExpectedTypes: Map[ScExpression, Option[ScType]] = Map.empty,
    untupledArguments:     Set[ScExpression]                 = Set.empty
  ): Set[ApplicabilityCandidate] = {
    import proc.*

    val resultBuilder = Set.newBuilder[ApplicabilityCandidate]
    val iterator      = expandedInput.iterator

    while (iterator.hasNext) {
      val applicabilityCandidate = iterator.next()
      val currentClauseTypeArgs  = typeArgsForArgClause(argClauseIdx)
      val currentClauseArgs      = valueArgsForArgClause(argClauseIdx)

      val actualTypeArgs =
        if (applicabilityCandidate.stripTypeArgs) Seq.empty
        else                                      currentClauseTypeArgs

      val isLastClause =
        !useScala3OverloadingRules || // we only check the first clause in scala 2
          argClauseIdx == Math.max(invocationClauses.size - 1, 0)

      val checkedCandidate = updateCandidateWithApplicabilityProblems(
        proc.place,
        applicabilityCandidate,
        checkWithImplicits,
        args,
        actualTypeArgs,
        currentClauseArgs,
        if (useExpectedType) expectedOption else () => None,
        selfConstructorResolve   = selfConstructorResolve,
        isUnderscore             = isUnderscore,
        shapesOnly               = shapesOnly,
        argClauseIdx             = argClauseIdx,
        isLastClause             = isLastClause,
        argumentExpectedTypes    = argumentExpectedTypes,
        // only needed for the full applicability check following the shape check
        recordArgumentPrototypes = shapesOnly && !isShapeResolve,
        deferredByShape          = !shapesOnly && resolveMode == ResolveMode.Narrow,
        untupledArguments        = untupledArguments
      )

      resultBuilder += checkedCandidate
    }
    resultBuilder.result()
  }

  /**
   * @return True, if `method` has repeated parameters
   */
  private def hasMalformedSignature(method: ScMethodLike) =
    method.parameterList.clauses.exists {
      _.parameters.dropRight(1).exists(_.isRepeatedParameter)
    }

  case class InvocationClause(
    targs: Option[Seq[ScTypeArgument]] = None,
    args:  Option[Seq[Expression]]     = None
  ) {
    assert(targs.isDefined || args.isDefined, "Either type args or value args must be defined")
  }

  object InvocationClause {
    def argsOnly(args: Seq[Expression]): InvocationClause = InvocationClause(args = args.toOption)
  }

  case class InvocationInfo(
    invocationClauses: Seq[InvocationClause],
    expectedType:      () => Option[ScType],
    isUnderscore:      Boolean,
    invokedExpr:       Option[ScExpression]
  )

  private def typeArgClause(typeArgs: Option[Seq[ScTypeArgument]]): Option[InvocationClause] =
    if (typeArgs.nonEmpty) InvocationClause(targs = typeArgs).toOption
    else                   None

  @tailrec
  def getInvocationInfo(
    ref:               PsiElement,
    e:                 PsiElement,
    invocationClauses: Seq[InvocationClause]       = Seq.empty,
    typeArgs:          Option[Seq[ScTypeArgument]] = None,
  ): InvocationInfo =
    e.getContext match {
      case generic: ScGenericCall if generic.referencedExpr == e =>
        val newTypeArgs = Option.when(generic.typeArguments.nonEmpty)(generic.typeArguments)

        if (typeArgs.isDefined) {
          //foo[A][B] case, since we cannot have back to back type parameter clauses,
          //the only option here is an expanded apply call foo[A].apply[B],
          //this is arguably a separate invocation altogether, so just short circuit here.
          //Otherwise, we end up with weird scenarios, e.g. typeOf(foo[A]) == typeOf(foo[A][B])
          //since they would resolve to the same apply method.
          val clause = typeArgClause(typeArgs)

          InvocationInfo(
            invocationClauses ++ clause,
            () => generic.expectedType(),
            isUnderscore = false,
            generic.referencedExpr.toOption
          )
        } else
          getInvocationInfo(
            ref,
            generic,
            invocationClauses,
            typeArgs = newTypeArgs,
          )
      case call: ScMethodCall if !call.isUpdateCall && call.getInvokedExpr == e =>
        val clause =
          InvocationClause(
            args  = call.argumentExpressions.toOption,
            targs = typeArgs
          )

        getInvocationInfo(
          ref,
          call,
          invocationClauses :+ clause,
          typeArgs = None,
        )
      case call: ScMethodCall if call.getInvokedExpr == e =>
        val args = call.argumentExpressions ++
          call.getContext.asInstanceOf[ScAssignment].rightExpression.toList

        val clause =
          InvocationClause(
            args = args.toOption,
            targs = typeArgs
          )

        getInvocationInfo(
          ref,
          call,
          invocationClauses :+ clause,
          typeArgs = None,
        )
      case section: ScUnderscoreSection =>
        val finalClause = typeArgClause(typeArgs)

        InvocationInfo(
          invocationClauses ++ finalClause,
          () => section.expectedType(),
          isUnderscore = true,
          None
        )
      case infix @ ScInfixExpr.withAssoc(baseExpr, `ref`, argument) =>
        val args =
          argument match {
            case tuple: ScTuple         => Option(tuple.exprs) // See SCL-2001
            case _: ScUnitExpr          => Option(Seq.empty) // See SCL-3485
            case e: ScParenthesisedExpr =>
              e.innerElement match {
                case Some(expr)           => Option(Seq(expr))
                case _                    => None
              }
            case rOp => Option(Seq(rOp))
          }

        //        val postFixRef =
        //          ScalaPsiElementFactory.createExpressionWithContextFromText(s"${baseExpr.getText} ${ref.getText}", infix)

        val clause =
          InvocationClause(
            args = args,
            targs = typeArgs
          )

        getInvocationInfo(
          ref,
          infix,
          invocationClauses :+ clause,
          typeArgs = None,
        )
      //        ContextInfo(
      //          invocationClauses,
      //          () => infix.expectedType(),
      //          isUnderscore = false,
      //          Option(postFixRef)
      //        )
      case parents: ScParenthesisedExpr                   => getInvocationInfo(ref, parents, invocationClauses, typeArgs)
      case postf: ScPostfixExpr if ref == postf.operation => getInvocationInfo(ref, postf, invocationClauses, typeArgs)
      case pref: ScPrefixExpr if ref == pref.operation    => getInvocationInfo(ref, pref, invocationClauses, typeArgs)
      case _ =>
        val finalClause = typeArgClause(typeArgs)

        val expectedType = () => e match {
          case expr: ScExpression => expr.expectedType()
          case _                  => None
        }

        InvocationInfo(
          invocationClauses ++ finalClause,
          expectedType,
          isUnderscore = false,
          None
        )
    }


  /**
   * Intermediate representation of a [[ScalaResolveResult]] going through a
   * clause-by-clause applicability checks.
   *
   * @param processedTypeParams       All type parameters processed up to this point.
   *                                  e.g.
   *                                  {{{
   *                                    def foo[A](a: A)[B](b: B)[C](c: C): Int = 1
   *                                  }}}
   *                                  At [[currentClauseIdx]] == 2, processing `[C](c: C)`,
   *                                  [[processedTypeParams]] would be `Seq(A, B)`.
   * @param shift                     If [[resolveResult]] is an apply/update method expansion — the invocation clause index
   *                                  at which it was expanded, e.g.
   *                                  {{{
   *                                    class Foo { def apply(x: Int) = 1 }
   *                                    def foo(x: Int): Foo = 2
   *                                    foo(1)(2)
   *                                  }}}
   *                                  At [[currentClauseIdx]] == 1 [[resolveResult]] would be an `apply` method on `Foo` and [[shift]]
   *                                  would be 1. Thus, effective invocation clause index is always [[currentClauseIdx]] - [[shift]].
   * @param stripTypeArgs             True if [[resolveResult]] is an apply/update method expansion and type arguments of the current invocation
   *                                  clause do NOT belong to it (but rather to the method whose result type was expanded), False otherwise.
   *                                  e.g.
   *                                  {{{
   *                                    class Foo[A] { def apply(x: A): Int = 1 }
   *                                    def foo[A]: Foo[A] = ???
   *                                    foo[Int](1)
   *                                  }}}
   *                                  Here `[Int]` type argument clause belongs to the `foo` method, not to `apply` [[resolveResult]].
   * @param usesSAMAdaptation         Whether this candidate was only applicable through SAM
   *                                  (Single Abstract Method) type adaptation. Used in overload resolution
   *                                  to prefer alternatives that are directly applicable over SAM-adapted ones.
   * @param usesDefaultParameterValue Whether applicability required default parameter values
   *                                  to fill missing arguments. Used in overload resolution
   *                                  (Scala 2 prefers alternatives without defaults).
   * @param usesAutoTupling           Whether auto-tupling was needed to make the call applicable.
   *                                  {{{
   *                                  def f(t: (Int, Int)): Unit = ...
   *                                  f(1, 2)  // auto-tupled to f((1, 2));
   *                                  }}}
   * @param argumentPrototypes        The types the arguments of the current clause are typed against,
   *                                  as found by the last shape check, see [[argumentExpectedTypes]].
   * @param functionLiteralParameterTypes The types of the parameters, the function literals with several parameters
   *                                  of the current clause correspond to, as found by the last shape check,
   *                                  see [[untupledFunctionLiterals]].
   */
  private case class ApplicabilityCandidate(
    resolveResult:                 ScalaResolveResult,
    processedTypeParams:           Seq[TypeParameter]        = Seq.empty,
    shift:                         Int                       = 0,
    var stripTypeArgs:             Boolean                   = false,
    usesSAMAdaptation:             Boolean                   = false,
    usesDefaultParameterValue:     Boolean                   = false,
    usesAutoTupling:               Boolean                   = false,
    argumentPrototypes:            Map[ScExpression, ScType] = Map.empty,
    functionLiteralParameterTypes: Map[ScExpression, ScType] = Map.empty
  ) {
    def effectiveClauseIdx(globalClauseIdx: Int): Int = globalClauseIdx - shift

    def isApplicable(withExpectedType: Boolean = false): Boolean =
      resolveResult.isApplicable(withExpectedType)

    def resetTypeArgsFlag(): Unit = stripTypeArgs = false
  }
}
