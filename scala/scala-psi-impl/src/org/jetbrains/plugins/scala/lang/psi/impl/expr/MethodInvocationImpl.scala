package org.jetbrains.plugins.scala.lang.psi.impl.expr

import com.intellij.lang.ASTNode
import com.intellij.psi.{PsiElement, PsiMethod}
import org.jetbrains.plugins.scala.NlsString
import org.jetbrains.plugins.scala.caches.{BlockModificationTracker, cachedWithRecursionGuard}
import org.jetbrains.plugins.scala.extensions._
import org.jetbrains.plugins.scala.lang.macros.evaluator.{MacroContext, MacroInvocationContext, ScalaMacroEvaluator}
import org.jetbrains.plugins.scala.lang.psi.ScalaPsiUtil._
import org.jetbrains.plugins.scala.lang.psi.api.InferUtil._
import org.jetbrains.plugins.scala.lang.psi.api.base.ScPrimaryConstructor
import org.jetbrains.plugins.scala.lang.psi.api.expr.ScExpression.ExpressionTypeResult
import org.jetbrains.plugins.scala.lang.psi.api.expr._
import org.jetbrains.plugins.scala.lang.psi.api.statements.ScFunction.CommonNames
import org.jetbrains.plugins.scala.lang.psi.api.statements.params.TypeParamIdOwner
import org.jetbrains.plugins.scala.lang.psi.api.statements.{ScEnumClassCase, ScFunction, ScFunctionDefinition, ScFunctionExt}
import org.jetbrains.plugins.scala.lang.psi.api.toplevel.imports.usages.ImportUsed
import org.jetbrains.plugins.scala.lang.psi.api.toplevel.typedef.{ScTemplateDefinition, ScTypeDefinition}
import org.jetbrains.plugins.scala.lang.psi.impl.toplevel.synthetic.ScSyntheticFunction
import org.jetbrains.plugins.scala.lang.psi.types.Compatibility.{PsiElementExt => _, _}
import org.jetbrains.plugins.scala.lang.psi.types._
import org.jetbrains.plugins.scala.lang.psi.types.api.designator.{DesignatorOwner, ScProjectionType}
import org.jetbrains.plugins.scala.lang.psi.types.api.{ContextFunctionType, FunctionType, ParameterizedType, TypeParameter, TypeParameterType}
import org.jetbrains.plugins.scala.lang.psi.types.nonvalue.{Parameter, ScMethodType, ScTypePolymorphicType}
import org.jetbrains.plugins.scala.lang.psi.types.recursiveUpdate.ScSubstitutor
import org.jetbrains.plugins.scala.lang.psi.types.result.{Failure, TypeResult}
import org.jetbrains.plugins.scala.lang.psi.{ElementScope, ScalaPsiBundle, ScalaPsiUtil}
import org.jetbrains.plugins.scala.lang.resolve.MethodTypeProvider._
import org.jetbrains.plugins.scala.lang.resolve.ResolveUtils.PsiElementForExpectedTypesEx
import org.jetbrains.plugins.scala.lang.resolve.{ResolveMode, ScalaResolveResult, ScalaResolveResultUtils}
import org.jetbrains.plugins.scala.lang.resolve.processor.DynamicResolveProcessor._

import scala.annotation.tailrec

abstract class MethodInvocationImpl(node: ASTNode) extends ScExpressionImplBase(node) with MethodInvocation {

  import MethodInvocationImpl._

  override protected def innerType(expectedType: Option[ScType]): TypeResult = innerTypeExt(expectedType).typeResult

  /**
   * The invocation typed against the expected type computed from its context,
   * this is what the details of the invocation (the target, matched parameters, etc.) are reported for.
   */
  private def innerTypeExt: InvocationData = innerTypeExt(this.expectedType())

  override def target: Option[ScalaResolveResult] = innerTypeExt.target

  override def applicationProblems: Seq[ApplicabilityProblem] = innerTypeExt match {
    case regularCase: RegularCase                              => regularCase.problems
    case SyntheticCase(regularCase, _, _, _)                   => regularCase.problems
    case FailureCase(_, problems) if problems.nonEmpty         => problems
    case FailureCase(Failure(`noSuitableMethodFoundError`), _) => Seq(DoesNotTakeParameters)
    case _                                                     => Seq.empty
  }

  override protected def matchedParametersInner: Seq[(Parameter, ScExpression, ScType)] = innerTypeExt match {
    case regularCase: RegularCase             => regularCase.matchedParameters
    case SyntheticCase(regularCase, _, _, _)  => regularCase.matchedParameters
    case _                                    => Seq.empty
  }

  override def matchedTypeParameters: Seq[(ScType, TypeParameter)] = innerTypeExt match {
    case regularCase: RegularCase         => regularCase.matchedTypeParameters
    case SyntheticCase(regularCase, _, _, _) => regularCase.matchedTypeParameters
    case _                                => Seq.empty
  }

  override def isAutoTupling: Boolean = innerTypeExt match {
    case regularCase: RegularCase         => regularCase.isAutoTupling
    case SyntheticCase(regularCase, _, _, _) => regularCase.isAutoTupling
    case _                                => false
  }

  override final def getImplicitFunction: Option[ScalaResolveResult] =
    applyOrUpdateElement.flatMap(_.implicitConversion)

  override private[psi] def implicitArgumentsOfInvokedExpression: Seq[ImplicitArgumentsClause] = innerTypeExt match {
    case syntheticCase: SyntheticCase => syntheticCase.invokedExpressionImplicits
    case _ => Seq.empty
  }

  override final def getImportsUsed: Set[ImportUsed] = applyOrUpdateElement match {
    case Some(srr) => srr.importsUsed
    case None      => Set.empty
  }

  override final def applyOrUpdateElement: Option[ScalaResolveResult] = innerTypeExt match {
    case syntheticCase: SyntheticCase if syntheticCase.isApplyOrUpdate => Some(syntheticCase.resolveResult)
    case regularCase: RegularCase =>
      regularCase.target.filter {
        srr =>
          val nameFits  = srr.name == CommonNames.Apply || srr.name == CommonNames.Update
          val isSugared = srr.innerResolveResult.isDefined
          nameFits && isSugared
      }
    case _ => None
  }

  /**
   * Whether this invocation, possibly in parentheses, is the qualifier of a selection, e.g. `fold0(List.empty)` in
   * `Option(1).fold0(List.empty).apply(f)`, or the operand of an infix, prefix or postfix operation, which is selected
   * on it, e.g. `inv(1)` in `inv(1) put ""`, see `isSelectionQualifier` of
   * [[org.jetbrains.plugins.scala.lang.psi.api.InferUtil.localTypeInferenceWithApplicabilityExt]].
   */
  private def isSelectionQualifier: Boolean = {
    @tailrec
    def isQualifier(expression: ScExpression): Boolean = expression.getContext match {
      case parenthesised: ScParenthesisedExpr => isQualifier(parenthesised)
      case reference: ScReferenceExpression   => reference.qualifier.contains(expression)
      case sugarCall: ScSugarCallExpr         => sugarCall.getBaseExpr == expression
      case _                                  => false
    }

    isQualifier(this)
  }

  //noinspection ScalaExtractStringToBundle
  private def innerTypeExt(expectedType: Option[ScType]): InvocationData =
    cachedWithRecursionGuard(
      "innerTypeExt",
      this,
      FailureCase(Failure("Recursive innerTypeExt"), Seq.empty): InvocationData,
      BlockModificationTracker(this),
      Tuple1(expectedType)
    ) {
      try {
        tryToGetInnerTypeExt(expectedType, useExpectedType = true)
      } catch {
        case _: SafeCheckException => tryToGetInnerTypeExt(expectedType, useExpectedType = false)
      }
    }

  //this method works for ScInfixExpression and ScMethodCall
  private def tryToGetInnerTypeExt(expectedType: Option[ScType], useExpectedType: Boolean): InvocationData = {
    lazy val isFirstClauseApplication: Boolean = !getEffectiveInvokedExpr.is[MethodInvocation]

    /**
     * Implicit in a narrow sense, using does not cut it.
     */
    @tailrec
    def implicitArgumentExpected(tpe: ScType): Boolean = tpe match {
      case tpt: ScTypePolymorphicType => implicitArgumentExpected(tpt.internalType)
      case mt: ScMethodType           => mt.hasImplicitKW
      case _                          => false
    }

    def updateTypeWithImplicitArgs(
      tpe:     ScType,
      srr:     Option[ScalaResolveResult],
      argKind: ImplicitClausePosition
    ): (ScType, Seq[ImplicitArgumentsClause]) = {
      // The invocation of `e`, but not a call that is only the context of a synthetic `e`,
      // like the body of a method for `super.method(...)`, see `ScFunctionDefinitionImpl.superMethodCall`
      @tailrec
      def methodInvocationContext(e: PsiElement): Option[ScMethodCall] = e.getContext match {
        case inv: ScMethodCall if inv.getInvokedExpr == e => Option(inv)
        case parens: ScParenthesisedExpr                  => methodInvocationContext(parens)
        case _                                            => None
      }

      def isUnaryAssignmentLhs: Boolean =
        this match {
          case prefix: ScPrefixExpr => ScPrefixExpr.isAssignmentLhs(prefix)
          case _                    => false
        }

      val context = methodInvocationContext(this)

      val shouldUpdate = argKind match {
        case ImplicitClausePosition.Leading =>
          val isExplicit =
            Compatibility.isExplicitUsingArgClause(argumentExpressions) ||
              implicitArgumentExpected(tpe)
              // arguments to old style `implicit` clauses don't have to be prefixed with `using` keyword

          isFirstClauseApplication && !isExplicit
        case ImplicitClausePosition.Trailing =>
          val isExplicit = context match {
            case Some(context) =>
              val args = context.argumentExpressions
              //2 cases:
              //next parameter clause is marked `using` + explicit `using` arg. clause
              //next parameter clause is marked `implicit` + any arg. clause
              Compatibility.isExplicitUsingArgClause(args) ||
                implicitArgumentExpected(tpe)
            case _ => false
          }

          !isExplicit
      }

      if (shouldUpdate && !isUnaryAssignmentLhs) {
        val isLeadingClause = argKind == ImplicitClausePosition.Leading

        val updateDeep =
          context.isEmpty &&
            !isLeadingClause &&
            expectedType.exists(FunctionType.isFunctionType)

        // the receiver of an extension method is applied before its leading clauses
        val followsAppliedClause = !isLeadingClause || srr.exists(_.isExtensionCall)

        // Scala 2 types the invocation again without the expected type, if the implicit arguments for the type
        // parameters inferred from it aren't found, see `adaptToImplicitMethod` in scalac's `Typers`, Scala 3 doesn't
        val (newType, arguments) =
          this.updatedWithImplicitArguments(
            tpe,
            checkExpectedType    = useExpectedType && !this.isInScala3File,
            updateDeep           = updateDeep,
            isLeadingClause      = isLeadingClause,
            followsAppliedClause = followsAppliedClause,
            isSelectionQualifier = isSelectionQualifier
          )

        val actualType =
          if (!isLeadingClause) srr.fold(newType)(widenEnumCaseCopyOrApplyMethod(newType, _, expectedType))
          else                  newType

        (actualType, arguments)
      } else (tpe, Seq.empty)
    }

    def updateType(`type`: ScType, canThrowSCE: Boolean = false): ScType =
      if (useExpectedType)
        updateAccordingToExpectedType(`type`, filterTypeParams = false, expectedType, this, canThrowSCE)
      else `type`

    // the invoked expression has no expected type
    getEffectiveInvokedExpr.getNonValueType(expectedType = None) match {
      case Right(scType) =>
        val capturedTypeParams = scType match {
          case ScTypePolymorphicType(_, tparams) => tparams.map(_.typeParamId)
          case _                                 => Seq.empty
        }

        val nonValueType = updateType(scType, canThrowSCE = true)

        val invokedResolveResult = getEffectiveInvokedExpr match {
          case ref: ScReferenceExpression => ref.bind()
          case _                          => None
        }

        // `using` arguments to a primary constructor with an empty first clause are passed to the clause after it,
        // e.g. `I(using 1)` is `new I()(using 1)` for `class I(implicit y: Int)` (`adaptToArgs` in the compiler)
        val withoutLeadingEmptyConstructorClause =
          if (
            isFirstClauseApplication &&
              Compatibility.isExplicitUsingArgClause(argumentExpressions) &&
              invokesPrimaryConstructor(getEffectiveInvokedExpr)
          ) withoutLeadingEmptyClause(nonValueType)
          else nonValueType

        val (withoutLeadingImplicitClauses, leadingImplicits) =
          updateTypeWithImplicitArgs(
            withoutLeadingEmptyConstructorClause,
            invokedResolveResult,
            ImplicitClausePosition.Leading
          )

        checkApplication(
          withoutLeadingImplicitClauses,
          invokedResolveResult,
          expectedType,
          useExpectedType
        ) match {
          case Some(regularCase) =>
            val inferredType = regularCase.inferredType

            val nextImplicitClauseBelongsToOtherExpr = this.isInScala3File && hasExplicitTypeArgumentsFollowing(this) &&
              (inferredType match {
                case ScTypePolymorphicType(_, tparams) =>
                  //If current type is polymorhic, there's two cases:
                  //1. Some type parameters (belonging to the original invocation)
                  //have not been inferred yet => implicit clause belongs to this invocation
                  //2. There is an interleaved type argument clause => implicit clause belongs to
                  //ScGenericCall
                  val ids = tparams.map(_.typeParamId)
                  ids.exists(id => !capturedTypeParams.contains(id))
                case _ => false
              })

            val (updatedType, trailingImplicits) =
              if (!nextImplicitClauseBelongsToOtherExpr) {
                updateTypeWithImplicitArgs(
                  inferredType,
                  invokedResolveResult,
                  ImplicitClausePosition.Trailing
                )
              } else (inferredType, Seq.empty)

            this.setImplicitArguments(leadingImplicits ++ trailingImplicits, expectedType)

            val matchedTParams =
              instantiatedByImplicitClauses(withoutLeadingEmptyConstructorClause, withoutLeadingImplicitClauses, leadingImplicits) ++
                regularCase.matchedTypeParameters ++
                instantiatedByImplicitClauses(inferredType, updatedType, trailingImplicits)

            regularCase.copy(inferredType = updatedType, matchedTypeParameters = matchedTParams)
          case _ =>
            val anchor =
              getEffectiveInvokedExpr match {
                case gen: ScGenericCall =>
                  val invoked = gen.bindInvokedExpr

                  val stripTypeArgs = invoked.forall { srr =>
                    ApplyOrUpdateInvocation.innerSrrHasTypeParameters(srr) ||
                      srr.elementHasTypeParameters
                  }

                  if (stripTypeArgs) gen
                  else               gen.referencedExpr
                case other => other
              }

            val applyOrUpdateCands = anchor.resolveApplyOrUpdateMethod(
              anchor,
              withoutLeadingImplicitClauses,
              mode          = ResolveMode.Full,
              withImplicits = true
            )

            applyOrUpdateCands match {
              case Array(applyRR) =>
                val srr = applyRR.mostInnerResolveResult
                val processedType = this.updateGenericType(nonValueType, srr).updateTypeOfDynamicCall(srr.isDynamic)

                val (withoutLeadingImplicitClauses, leadingImplicitsApply) =
                  updateTypeWithImplicitArgs(processedType, srr.toOption, ImplicitClausePosition.Leading)

                val updatedProcessedType  = updateType(withoutLeadingImplicitClauses)
                val maybeRegularCase      = checkApplication(updatedProcessedType, srr.toOption, expectedType, useExpectedType)

                val regularCase = maybeRegularCase.getOrElse {
                  RegularCase(updatedProcessedType, srr.toOption, Seq(DoesNotTakeParameters))
                }

                val withUpdatedType = {
                  val (updatedWithImplicits, trailingImplicitsApply) =
                    updateTypeWithImplicitArgs(
                      regularCase.inferredType,
                      srr.toOption,
                      ImplicitClausePosition.Trailing
                    )

                  this.setImplicitArguments(leadingImplicits ++ leadingImplicitsApply ++ trailingImplicitsApply, expectedType)

                  val matchedTParams =
                    instantiatedByImplicitClauses(processedType, withoutLeadingImplicitClauses, leadingImplicitsApply) ++
                      regularCase.matchedTypeParameters ++
                      instantiatedByImplicitClauses(regularCase.inferredType, updatedWithImplicits, trailingImplicitsApply)

                  regularCase.copy(inferredType = updatedWithImplicits, matchedTypeParameters = matchedTParams)
                }

                SyntheticCase(
                  withUpdatedType,
                  srr,
                  maybeRegularCase.isDefined,
                  leadingImplicits
                )
              case _ =>
                val problems = applyOrUpdateCands.flatMap(_.problems)
                FailureCase(Failure(noSuitableMethodFoundError), problems.toSeq)
            }
        }
      case left@Left(_) => FailureCase(left)
    }
  }

  private def tuplizyCase(
    expressions:        Seq[Expression],
    maybeResolveResult: Option[ScalaResolveResult],
    typeParameters:     Seq[TypeParameter],
    useExpectedType:    Boolean,
  )(function:           Seq[Expression] => (ScType, ApplicabilityCheckResult)
  ): RegularCase = {
    def asRegularCase(expressions: Seq[Expression]): RegularCase = {
      val (tp, applicability @ ApplicabilityCheckResult(problems, _, _, matched)) = function(expressions)

      val sanitizedTp = tp match {
        case ScTypePolymorphicType(internal, Seq()) => internal
        case _                                      => tp
      }

      // the type parameters, which the type leaves uninstantiated, are matched where they are instantiated, e.g. `A` of
      // `def foo[A](a: A)[B](b: B)` by `foo(1)("text")` rather than by `foo(1)`, or of `make(1)` by the selection of `put`
      // in `make(1).put("")`, see SelectionTypeArguments
      val openIds = openTypeParamIds(tp)

      val matchedTParams =
        instancesOf(typeParameters, applicability.constraints, canThrowSCE = useExpectedType)
          .filterNot { case (_, typeParameter) => openIds(typeParameter.typeParamId) }

      RegularCase(
        sanitizedTp,
        maybeResolveResult,
        problems,
        matched.map(m => (m.parameter, m.argument, m.tpe)),
        matchedTParams
      )
    }

    def tupledWithSubstitutedType =
      tupled(expressions, this)
        .map(asRegularCase)
        .flatMap(_.withSubstitutedType)
        .map(_.copy(isAutoTupling = true))

    val nonTupled = asRegularCase(expressions)
    nonTupled.withSubstitutedType
      .orElse(tupledWithSubstitutedType)
      .getOrElse(nonTupled)
  }

  /**
   * The instances of `typeParameters`, which `constraints` and the bounds of them give, as the local type inference
   * instantiates them, see `localTypeInferenceWithApplicabilityExt` in [[org.jetbrains.plugins.scala.lang.psi.api.InferUtil]]
   */
  private def instancesOf(
    typeParameters: Seq[TypeParameter],
    constraints:    ConstraintSystem,
    canThrowSCE:    Boolean
  ): Seq[(ScType, TypeParameter)] =
    constraints
      .substitutionBounds(canThrowSCE = canThrowSCE, widenInferredTypeArguments = true)
      .toSeq
      .flatMap { initialBounds =>
        constraintsWithTypeParameterBounds(constraints, initialBounds, typeParameters)
          .substitutionBounds(canThrowSCE = canThrowSCE, widenInferredTypeArguments = true)
          .toSeq
          .flatMap { bounds =>
            typeParameters.map { typeParameter =>
              bounds.substitutor(TypeParameterType(typeParameter)).removeAbstracts -> typeParameter
            }
          }
      }

  /** The ids of the type parameters, which `tpe` leaves uninstantiated */
  private def openTypeParamIds(tpe: ScType): Set[Long] = tpe match {
    case ScTypePolymorphicType(_, typeParameters) => typeParameters.map(_.typeParamId).toSet
    case _                                        => Set.empty
  }

  /**
   * The type parameters, which `before` leaves uninstantiated and the implicit `clauses` applied to it, resulting in
   * `after`, instantiate, with their instances, e.g. `A` and `B` of `h(1)` with `def h[A, B](a: A)(using Conv[A, B]): B`.
   * In Scala 3 `A` is instantiated before the implicit search, as the applied argument clause constrains it, and the
   * found argument constrains `B`, see `updateTypeWithImplicitParameters` in [[org.jetbrains.plugins.scala.lang.psi.api.InferUtil]]
   */
  private def instantiatedByImplicitClauses(
    before:  ScType,
    after:   ScType,
    clauses: Seq[ImplicitArgumentsClause]
  ): Seq[(ScType, TypeParameter)] = before match {
    case ScTypePolymorphicType(_, typeParameters) if clauses.nonEmpty =>
      val openIds     = openTypeParamIds(after)
      val constraints = clauses.foldLeft(ConstraintSystem.empty)(_ + _.constraints)

      instancesOf(typeParameters, constraints, canThrowSCE = false)
        .filterNot { case (_, typeParameter) => openIds(typeParameter.typeParamId) }
    case _ => Seq.empty
  }

  private def replaceLastComponent(in: ScType, replaceWith: ScType => ScType): ScType = in match {
    case FunctionType(res, args) => FunctionType((replaceLastComponent(res, replaceWith), args))
    case t                       => replaceWith(t)
  }

  private def widenToDirectParents(tpe: ScType): ScType = {
    @tailrec
    def directParents(tpe: ScType): Seq[ScType] = tpe match {
      case ParameterizedType(des, args) =>
        des match {
          case DesignatorOwner(tdef: ScTemplateDefinition) =>
            val subst = ScSubstitutor.bind(tdef.getTypeParameters, args)
            tdef.superTypes.map(subst)
          case _ => Seq.empty
        }
      case DesignatorOwner(tdef: ScTemplateDefinition) =>
        tdef.superTypes
      case ScProjectionType(projected, _) =>
        directParents(projected)
      case _ => Seq.empty
    }

    val parentTypes = directParents(tpe)

    if (parentTypes.isEmpty)        tpe
    else if (parentTypes.size == 1) parentTypes.head
    else                            ScCompoundType(parentTypes)(using tpe.projectContext)
  }

  /**
   * If a method resolves to synthetic copy/apply method of an enum case,
   * widen its return type to the underlying type as long as it is
   * compatible with the expected type.
   */
  private def widenEnumCaseCopyOrApplyMethod(
    tpe:          ScType,
    methodSrr:    ScalaResolveResult,
    expectedType: Option[ScType]
  ): ScType =
    methodSrr match {
      case ScalaResolveResult(method: ScFunctionDefinition, _) if method.isSynthetic =>
        val cls = method.containingClass.asInstanceOf[ScTypeDefinition]

        if ((method.isApplyMethod || method.isCopyMethod) && ScalaPsiUtil.getCompanionModule(cls).exists(_.is[ScEnumClassCase])) {
          val widened = replaceLastComponent(tpe.inferValueType, widenToDirectParents)

          if (expectedType.forall(widened.conforms)) widened
          else                                              tpe
        } else tpe
      case _ => tpe
    }

  private def checkApplication(
    invokedType:        ScType,
    maybeResolveResult: Option[ScalaResolveResult],
    expectedType:       Option[ScType],
    useExpectedType:    Boolean
  ): Option[RegularCase] = {
    val fromMacroExpansion =
      maybeResolveResult
        .flatMap(res => this.checkMacro(res, expectedType).orElse(this.checkMacroExpansion(res)))
        .map(RegularCase(_, maybeResolveResult))

    if (fromMacroExpansion.isDefined) return fromMacroExpansion

    def resolveResultIsPostfixPrefixOrEmptyParenFunction = maybeResolveResult.exists {
      rr =>
        val e = rr.element

        def isFun = e.is[ScSyntheticFunction, ScFunction]
        def isPostfixOrPrefix = isInstanceOf[ScPrefixExpr] || isInstanceOf[ScPostfixExpr]

        isFun && isPostfixOrPrefix || {
          val fn = e.asOptionOf[ScFunction].filterNot(_.name == CommonNames.Apply)
          fn.exists(_.hasEmptyParenSuperMethod)
        }
    }

    val maybeTuple = invokedType match {
      case pTpe @ ScTypePolymorphicType(ScMethodType(returnType, parameters, _), _) =>
        Option((returnType, parameters, Option(pTpe)))
      case pTpe @ ScTypePolymorphicType(FunctionTypeParameters(returnType, parameters), _) =>
        Option((returnType, parameters, Option(pTpe)))
      case ScMethodType(returnType, parameters, _)                => Option((returnType, parameters, None))
      case ty if resolveResultIsPostfixPrefixOrEmptyParenFunction => Option((ty, Seq.empty, None))
      case _                                                      => None
    }

    maybeTuple.map {
      case (returnType, parameters, maybePolymorphicType) =>
        val function: Seq[Expression] => (ScType, ApplicabilityCheckResult) = maybePolymorphicType match {
          case Some(polymorphicType) =>

            // the arguments are typed against the prototypes of the parameter types, which are inferred from
            // the result type of a context function expected type, like ExpectedTypesImpl does
            val unwrappedExpectedType = expectedType.map {
              case ContextFunctionType(resultType, _) => resultType
              case other                              => other
            }

            val paramSubst =
              polymorphicType.argsProtoTypeSubst(
                unwrappedExpectedType,
                withTypeParameterBounds = this.isInScala3File
              )

            localTypeInferenceWithApplicabilityExt(
              returnType,
              parameters,
              _: Seq[Expression],
              polymorphicType.typeParameters,
              canThrowSCE          = useExpectedType,
              paramSubst           = paramSubst.toOption,
              scala3Inference      = this.isInScala3File,
              isSelectionQualifier = isSelectionQualifier
            )
          case _ =>
            (expressions: Seq[Expression]) => {
              val conformanceResult = checkMethodApplicability(
                parameters,
                expressions,
                withImplicits = true,
                shapesOnly    = false
              )

              (returnType, conformanceResult)
            }
        }

        val args = maybeResolveResult.fold(argumentExpressions: Seq[Expression])(arguments)
        val typeParameters = maybePolymorphicType.fold(Seq.empty[TypeParameter])(_.typeParameters)
        tuplizyCase(args, maybeResolveResult, typeParameters, useExpectedType)(function)
    }
  }

  private def arguments(srr: ScalaResolveResult)
                       (implicit elementScope: ElementScope): Seq[Expression] = {
    val updateArgument =
      if (srr.name == CommonNames.Update)
        getContext match {
          case ScAssignment(call: ScMethodCall, Some(right)) if call == this => Seq(right)
          case _                                                             => Seq.empty
        }
      else Seq.empty

    argumentExpressions ++ updateArgument match {
      case arguments if isApplyDynamicNamed(srr) =>
        arguments.collect {
          case ScAssignment(left: ScReferenceExpression, Some(right)) if left.qualifier.isEmpty => right
          case argument                                                                         => argument
        }.map { expr =>
          (
            checkImplicits:  Boolean,
            isShape:         Boolean,
            expectedOption:  Option[ScType],
            _:               Boolean,
            _:               Boolean
          ) =>
          {
            expr.getTypeAfterImplicitConversion(
              checkImplicits,
              isShape,
              expectedOption.map {
                case SecondType(t) => t
                case t             => t
              }
            ) match {
              case ExpressionTypeResult(typeResult, imports, _, _) =>
                ExpressionTypeResult(typeResult.map(SecondType(_, context = expr)), imports)
            }
          }
        }
      case arguments => arguments
    }
  }
}

object MethodInvocationImpl {
  private val noSuitableMethodFoundError: NlsString = NlsString(ScalaPsiBundle.message("suitable.method.not.found"))

  @tailrec
  private def invokesPrimaryConstructor(invoked: ScExpression): Boolean = invoked match {
    case call: ScGenericCall        => invokesPrimaryConstructor(call.referencedExpr)
    case ref: ScReferenceExpression => ref.bind().exists(_.element.is[ScPrimaryConstructor])
    case _                          => false
  }

  /** A method type without its first clause, if that clause is empty and followed by an implicit clause */
  private def withoutLeadingEmptyClause(tpe: ScType): ScType = tpe match {
    case ScTypePolymorphicType(internal, typeParams) =>
      ScTypePolymorphicType(withoutLeadingEmptyClause(internal), typeParams)
    case ScMethodType(implicitClause @ ScMethodType(_, _, true), Seq(), false) =>
      implicitClause
    case _ =>
      tpe
  }

  private object FunctionTypeParameters {

    def unapply(`type`: ScType)
               (implicit elementScope: ElementScope, context: Context): Option[(ScType, Seq[Parameter])] = `type` match {
      case FunctionType(returnType, types) =>
        elementScope.getFunctionTrait(types.length)
          .flatMap(_.functions.find(_.isApplyMethod))
          .map { applyFunction =>
            (returnType, parameters(applyFunction, types))
          }
      case _ => None
    }

    private def parameters(applyFunction: ScFunction, types: Seq[ScType]): Seq[Parameter] =
      applyFunction.parameters.zip(types).mapWithIndex {
        case ((parameter, tp), i) =>
          Parameter("v" + (i + 1), None, tp, tp, index = i, psiParam = Some(parameter))
      }
  }

  private object SecondType {

    def apply(`type`: ScType, context: PsiElement)(implicit elementScope: ElementScope): ScType = {
      val maybeStringType = elementScope.getCachedClass("java.lang.String")
        .map(ScalaType.designator(_))

      api.TupleType(Seq(maybeStringType.getOrElse(api.Any), `type`), context)
    }

    def unapply(`type`: ScType)(implicit context: Context): Option[ScType] = `type` match {
      case api.TupleType(Seq(_, result)) => Some(result)
      case _ => None
    }
  }

  private implicit class MethodInvocationExt(private val invocation: MethodInvocationImpl) extends AnyVal {

    def checkMacroExpansion(result: ScalaResolveResult): Option[ScType] =
      ScalaMacroEvaluator.getInstance(invocation.getProject)
        .expandMacro(result.element, MacroInvocationContext(invocation, result))
        .flatMap(_.getNonValueType().toOption)

    def checkMacro(result: ScalaResolveResult, expectedType: Option[ScType]): Option[ScType] =
      ScalaMacroEvaluator
        .getInstance(invocation.getProject)
        .checkMacro(
          result.element,
          MacroContext(invocation.getContext, expectedType))

    def updateGenericType(`type`: ScType, resolveResult: ScalaResolveResult): ScType =
      withTypeParametersOfInvoked(`type`, polymorphicType(resolveResult))

    private def polymorphicType(result: ScalaResolveResult): ScType = {
      result.element.asInstanceOf[PsiMethod]
        .methodTypeProvider(invocation.elementScope)
        .polymorphicType(result.substitutor,
          dropExtensionClauses = result.shouldDropExtensionClauses,
          extensionOwner = result.exportedInExtension,
          extensionReceiverApplied = result.isExtensionCall)
    }
  }

  private sealed trait InvocationData {
    def target: Option[ScalaResolveResult]
    def typeResult: TypeResult
  }

  private case class RegularCase(
    inferredType:          ScType,
    override val target:   Option[ScalaResolveResult],
    problems:              Seq[ApplicabilityProblem]              = Seq.empty,
    matchedParameters:     Seq[(Parameter, ScExpression, ScType)] = Seq.empty,
    matchedTypeParameters: Seq[(ScType, TypeParameter)]           = Seq.empty,
    isAutoTupling:         Boolean                                = false
  ) extends InvocationData {

    override def typeResult: TypeResult = Right(inferredType)

    def withSubstitutedType: Option[RegularCase] = (problems, matchedParameters) match {
      case (Seq(), Seq()) => Some(this)
      case (Seq(), matchedParams) =>
        val paramSubstitutor = ScSubstitutor.paramToType(matchedParams.map(_._1), matchedParams.map(_._3))
        val `type`           = paramSubstitutor(inferredType)
        Some(copy(inferredType = `type`))
      case _ => None
    }
  }

  private case class SyntheticCase(full: RegularCase, resolveResult: ScalaResolveResult, isApplyOrUpdate: Boolean,
                                   invokedExpressionImplicits: Seq[ImplicitArgumentsClause])
    extends InvocationData {
    override def target: Option[ScalaResolveResult] = Some(resolveResult)
    override def typeResult: TypeResult = full.typeResult
  }

  private case class FailureCase(
    override val typeResult: TypeResult,
    problems:                Seq[ApplicabilityProblem] = Seq.empty
  ) extends InvocationData {
    override def target: Option[ScalaResolveResult] = None
  }
}
