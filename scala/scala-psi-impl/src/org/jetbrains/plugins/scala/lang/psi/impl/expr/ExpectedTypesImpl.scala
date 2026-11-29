package org.jetbrains.plugins.scala.lang.psi.impl.expr

import com.intellij.psi._
import com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.plugins.scala.extensions.{ObjectExt, PsiElementExt, PsiNamedElementExt, PsiTypeExt}
import org.jetbrains.plugins.scala.externalLibraries.kindProjector.KindProjectorUtil.{Lambda, LambdaSymbolic}
import org.jetbrains.plugins.scala.lang.psi.{ElementScope, ScalaClassLookup}
import org.jetbrains.plugins.scala.lang.psi.ScalaPsiUtil.{inNameContext, withTypeParametersOfInvoked}
import org.jetbrains.plugins.scala.lang.psi.api.InferUtil
import org.jetbrains.plugins.scala.lang.psi.api.base.ScConstructorInvocation
import org.jetbrains.plugins.scala.lang.psi.api.base.patterns.{ScCaseClause, ScCaseClauses, ScReferencePattern, ScTuplePattern, ScWildcardPattern}
import org.jetbrains.plugins.scala.lang.psi.api.base.types.{ScSequenceArg, ScTupleTypeElement, ScTypeElement}
import org.jetbrains.plugins.scala.lang.psi.api.expr.ExpectedTypes._
import org.jetbrains.plugins.scala.lang.psi.api.expr._
import org.jetbrains.plugins.scala.lang.psi.api.statements.ScFunction.CommonNames
import org.jetbrains.plugins.scala.lang.psi.api.statements._
import org.jetbrains.plugins.scala.lang.psi.api.statements.params.{ScClassParameter, ScParameter}
import org.jetbrains.plugins.scala.lang.psi.api.toplevel.typedef.ScMember
import org.jetbrains.plugins.scala.lang.psi.api.toplevel.{ScEarlyDefinitions, ScTypeParametersOwner, ScTypedDefinition}
import org.jetbrains.plugins.scala.lang.psi.impl.expr.ExpectedTypesImpl._
import org.jetbrains.plugins.scala.lang.psi.impl.toplevel.typedef.TypeDefinitionMembers
import org.jetbrains.plugins.scala.lang.psi.types.api._
import org.jetbrains.plugins.scala.lang.psi.types.api.designator.ScDesignatorType
import org.jetbrains.plugins.scala.lang.psi.types.nonvalue.{Parameter, ScMethodType, ScTypePolymorphicType}
import org.jetbrains.plugins.scala.lang.psi.types.recursiveUpdate.ScSubstitutor
import org.jetbrains.plugins.scala.lang.psi.types.result._
import org.jetbrains.plugins.scala.lang.psi.types.{api, _}
import org.jetbrains.plugins.scala.lang.refactoring.util.ScalaNamesUtil
import org.jetbrains.plugins.scala.lang.resolve.MethodTypeProvider._
import org.jetbrains.plugins.scala.lang.resolve.ResolveUtils.PsiElementForExpectedTypesEx
import org.jetbrains.plugins.scala.lang.resolve.{ResolveMode, ScalaResolveResult}
import org.jetbrains.plugins.scala.lang.resolve.processor.DynamicResolveProcessor._
import org.jetbrains.plugins.scala.project.ProjectPsiElementExt
import org.jetbrains.plugins.scala.project.ScalaLanguageLevel.{Scala_2_12, Scala_2_13, Scala_3_0}
import org.jetbrains.plugins.scala.util.ScEquivalenceUtil

import scala.annotation.tailrec

class ExpectedTypesImpl extends ExpectedTypes {
  /**
   * Do not use this method inside of resolve or type inference.
   * Using this leads to SOE.
   */
  override def smartExpectedType(expr: ScExpression, fromUnderscore: Boolean = true): Option[ScType] =
    smartExpectedTypeEx(expr, fromUnderscore).map(_._1)

  def smartExpectedTypeEx(expr: ScExpression, fromUnderscore: Boolean = true): Option[ParameterType] = {
    val types = expectedExprTypes(expr, withResolvedFunction = true, fromUnderscore = fromUnderscore)

    filterAlternatives(types.toSeq, expr)
  }

  override def expectedExprType(expr: ScExpression, fromUnderscore: Boolean = true): Option[ParameterType] = {
    val types = expr.expectedTypesEx(fromUnderscore)

    filterAlternatives(types.toSeq, expr)
  }

  override def expectedTypeFromAlternatives(expr: ScExpression, alternatives: Seq[ScType]): Option[ScType] =
    filterAlternatives(alternatives.map((_, None)), expr).map(_._1)

  private def filterAlternatives(
    types: Seq[ParameterType],
    place: PsiElement
  ): Option[ParameterType] = {
    val distinct =
      types.sortBy {
        case (_: ScAbstractType, _) => 1
        case _                      => 0
      }.distinctBy {
        case (ScAbstractType(_, lower, upper), _) if lower == upper => lower
        case (t, _)                                                 => t
      }

    if (distinct.isEmpty)        None
    else if (distinct.size == 1) distinct.headOption
    else {
      val tpes = distinct.map(_._1)
      expectedFunctionTypeFromOverloadedAlternatives(tpes, place)
    }
  }

  private def onlyOne[T](types: Seq[T]): Option[T] =
    if (types.size == 1) types.headOption
    else                 None

  /** Returns arity of the functional literal `e`, taking tupling into account. */
  private def aritiesOf(e: PsiElement): Arity = {
    import Arity._

    e match {
      case block: ScBlockExpr if block.isPartialFunction   => aritiesOf(block.caseClauses.get)
      case clauses: ScCaseClauses                          => clauses.caseClause.pattern.fold(NotAFunction : Arity)(aritiesOf)
      case _: ScReferencePattern                           => FunctionLiteral(1)
      case tuple: ScTuplePattern                           => TuplePattern(tuple.subpatterns.size)
      case fn: ScFunctionExpr                              => FunctionLiteral(fn.parameters.size)
      case e: ScExpression =>
        val underscores = ScUnderScoreSectionUtil.underscores(e).size
        if (underscores == 0) NotAFunction
        else                  FunctionLiteral(underscores)
      case _ => NotAFunction
    }
  }

  /**
   * When type checking a function literal supplied to an overloaded method
   * we first filter expected types based on function arity and then if scalaVersion >= 2.13
   * merge function-like types with equivalent parameters (more on that below).
   *
   * See: https://github.com/scala/scala/pull/6871
   * We only provide an expected type (for each argument position) when:
   * - there is at least one FunctionN type expected by one of the overloads:
   *   in this case, the expected type is a FunctionN[Ti, ?], where Ti are the argument types (they must all be =:=),
   *   and the expected result type is elided using a wildcard.
   *   This does not exclude any overloads that expect a SAM, because they conform to a function type through SAM conversion
   * - OR: all overloads expect a SAM type of the same class, but with potentially varying result types (argument types must be =:=)
   *       (this last case is not actually working due to a bug in scalac ¯\_(ツ)_/¯ https://github.com/scala/bug/issues/11703)
   * */
  import FunctionTypeMarker._
  private case class FunctionLikeTpe(
    marker:    FunctionTypeMarker,
    resTpe:    ScType,
    paramTpes: Seq[ScType],
    fromTpe:   ScType
  ) {
    def instantiate(implicit scope: ElementScope): ScType = marker match {
      case PF        => PartialFunctionType((resTpe, paramTpes.head))
      case FunctionN => FunctionType((resTpe, paramTpes))
      case _         => fromTpe
    }
  }

  private def expectedFunctionTypeFromOverloadedAlternatives(
    alternatives: Seq[ScType],
    e:            PsiElement
  ): Option[ParameterType] = {
    implicit val context: Context = Context(e)

    def equiv(ltpe: ScType, rtpe: ScType): Boolean = {
      val comparingAbstractTypes = ltpe.is[ScAbstractType] && rtpe.is[ScAbstractType]
      ltpe.equiv(rtpe, ConstraintSystem.empty, falseUndef = !comparingAbstractTypes).isRight
    }

    implicit val scope: ElementScope = e.elementScope

    lazy val (canMergeParamTpes, canLubParamTpes, canUntuple) = {
      val languageLevel = e.scalaLanguageLevelOrDefault
      (languageLevel >= Scala_2_13, languageLevel == Scala_2_12, languageLevel >= Scala_3_0)
    }

    lazy val expectedArity    = aritiesOf(e)
    lazy val functionLikeType = FunctionLikeType(e)

    def paramTpesMatch(lhs: Seq[ScType], rhs: Seq[ScType]): Boolean =
      lhs.isEmpty || lhs.corresponds(rhs)(equiv)

    @tailrec
    def mergeFunctionLikeTpes(
      tpes:   Iterator[FunctionLikeTpe],
      result: FunctionLikeTpe
    ): Option[ScType] =
      if (tpes.isEmpty) result.instantiate.toOption
      else {
        val FunctionLikeTpe(marker, rtpe, ptpes, _) = tpes.next()

        if (!paramTpesMatch(result.paramTpes, ptpes))
          /* One of the expected types is a function-like type of correct arity
           but with mismatched parameter types, FAIL */
          None
        else {
          val returnTypesEquiv = equiv(result.resTpe, rtpe)

          val resultingMarker = (result.marker, marker) match {
            case (SAM(cls1), SAM(cls2)) =>
              if (returnTypesEquiv && ScEquivalenceUtil.smartEquivalence(cls1, cls2))
                /* technically, the spec says we should merge SAM with same class but different
                * result types, but scalac implementation is different/bugged */
                marker.toOption
              else None
            case (lhs, rhs) => Ordering[FunctionTypeMarker].max(lhs, rhs).toOption
          }

          resultingMarker match {
            case Some(newMarker) =>
              val newResTpe = if (returnTypesEquiv) rtpe else Any
              val newResult = result.copy(marker = newMarker, resTpe = newResTpe)
              mergeFunctionLikeTpes(tpes, newResult)
            case None => None
          }
        }
      }

    /** Produce expected type by lub-ing parameter types of alternatives
     * Do nothing if [[e]] is a method reference or function literal with
     * explicit type ascriptions. */
    def lubParamTpes(alts: List[FunctionLikeTpe]): Option[ScType] =
      e match {
        case ref: ScReferenceExpression if !ScUnderScoreSectionUtil.isUnderscoreFunction(ref) => None
        case fn: ScFunctionExpr if fn.parameters.forall(_.typeElement.isDefined)              => None
        case _ =>
          val paramLubs = alts.map(_.paramTpes).transpose.map(_.lub())
          FunctionType((Any, paramLubs)).toOption
      }

    /** Filter expected type alternatives by arity,
     * short circuit if there are non-functionlike types present */
    @annotation.tailrec
    def filterByArity(tpes: Iterator[ScType], acc: List[FunctionLikeTpe] = List.empty): List[FunctionLikeTpe] =
      if (tpes.isEmpty) acc
      else tpes.next() match {
        case t @ functionLikeType(marker, resTpe, ptpes) =>
          val ptTupleArity =
            if (canUntuple && ptpes.size == 1)
              ptpes.head match {
                case TupleType(comps) => comps.size.toOption
                case _                => None
              }
            else None

          if (expectedArity.matches(ptpes.size) || ptTupleArity.exists(expectedArity.matches)) {
            if (acc.headOption.exists(_.paramTpes.size != ptpes.size)) List.empty
            else {
              val ftpe = FunctionLikeTpe(marker, resTpe, ptpes, t)
              filterByArity(tpes, ftpe :: acc)
            }
          } else filterByArity(tpes, acc)
        case _ => List.empty
      }

    val correctArity = filterByArity(alternatives.iterator)

    val result =
      if (correctArity.isEmpty)   None
      else if (canMergeParamTpes) mergeFunctionLikeTpes(correctArity.tail.iterator, correctArity.head)
      else if (canLubParamTpes)   lubParamTpes(correctArity)
      else                        onlyOne(correctArity).map(_.resTpe)

    result.map(_ -> None)
  }

  /**
   * @return (expectedType, expectedTypeElement)
   */
  override def expectedExprTypes(expr: ScExpression, withResolvedFunction: Boolean = false,
                                 fromUnderscore: Boolean = true): Array[ParameterType] = {
    import expr.projectContext
    implicit val context: Context = Context(expr)

    val sameInContext = expr.getDeepSameElementInContext

    /**
     * Propagates the expected types of the parent expression to one of its nested expressions.
     *
     * For ordinary expected-type propagation the source type element is still meaningful:
     * it is the declared type that, for example, can be changed by ChangeTypeFix.
     *
     * When a context-function expected type is unwrapped, the resulting expected type is derived
     * from the original one and no longer corresponds to the original type element.
     *
     * See SCL-24903, SCL-23387
     */
    def expectedTypesUnwrapContextFunction(e: ScExpression, fromUnderscore: Boolean): Array[ParameterType] = {
      val expectedType = e.expectedTypesEx(fromUnderscore)
      expectedType.map {
        case (expectedType, typeElement) =>
          val unwrappedExpectedType = ExpectedTypePropagation.nested(expectedType, expr)
          val unwrappedTypeElement =
            // Keep the type element only when the propagated expected type is unchanged, see SCL-25481.
            // Otherwise, the type element still points at the outer declaration, not at the derived result type.
            if (unwrappedExpectedType == expectedType) typeElement
            else None

          unwrappedExpectedType -> unwrappedTypeElement
      }
    }

    /**
     * The mode the invoked method is resolved in, to derive the expected type of its argument `sameInContext` from.
     *
     * In Scala 3 the expected type of a deferred argument (a function literal with missing parameter types) is derived
     * from the alternatives, which are applicable to the other arguments, see [[ResolveMode.Narrow]].
     * Only deferred arguments may use it, since `Narrow` resolve types all the other arguments, which therefore
     * mustn't use it to compute their own expected types.
     */
    lazy val resolveMode: ResolveMode =
      if (withResolvedFunction)                   ResolveMode.Full
      else if (isDeferredArgument(sameInContext)) ResolveMode.Narrow
      else                                        ResolveMode.Shape

    def mapResolves(resolves: Array[ScalaResolveResult], types: Array[TypeResult]): Array[ResolvedType] =
      resolves.zip(types).map {
        case (r, tp) =>
          val syntheticKindProjectorApplyNames = Set(Lambda, LambdaSymbolic)

          val actualType = r match {
            // An apply method inserted after the leading using clause of the invoked method, whose result type
            // may only be determined by the implicit arguments, e.g. `foo(x => x + 1)` with
            // `def foo[A](using Foo[A]): Bar[A]` or `def foo(using f: Foo): Bar[f.T]`. The apply method is resolved
            // after the implicit arguments are applied to the type of the invoked method, see computeExpectedParamType
            case ScalaResolveResult.ApplyMethodInnerResolve(_) if tp.exists(hasLeadingUsingClause) => tp
            case srr @ ScalaResolveResult(fun: ScFunction, s: ScSubstitutor) if fun.name == CommonNames.Apply =>
              if (srr.innerResolveResult.exists(inner => syntheticKindProjectorApplyNames.contains(inner.name)))
                tp
              else {
                val applyType = fun.polymorphicType(s,
                  dropExtensionClauses = r.shouldDropExtensionClauses,
                  extensionOwner = r.exportedInExtension,
                  extensionReceiverApplied = r.isExtensionCall)

                srr match {
                  // `tp` is the type of the method that `apply` is invoked on the result of, whose undetermined type
                  // parameters are inferred together with the ones of `apply`, e.g. `R` of `def scoped[R]: Scoped[R]`
                  case ScalaResolveResult.ApplyMethodInnerResolve(_) =>
                    Right(tp.fold(_ => applyType, withTypeParametersOfInvoked(_, applyType)))
                  // In Scala 3 an explicit `apply` keeps the uninstantiated type parameters of its qualifier, which
                  // the members refer to as type parameters (see `processQualifier` in `ReferenceExpressionResolver`),
                  // as the type of the reference does (see `convertBindToType`), e.g. `B` for
                  // `Seq(1).foldLeft0(List.empty).apply((acc, x) => acc :+ x)` with
                  // `def foldLeft0[B](z: B): ((B, A) => B) => B`
                  case _ if expr.isInScala3File && srr.unresolvedTypeParameters.exists(_.nonEmpty) =>
                    val unresolved = srr.unresolvedTypeParameters.get

                    Right(applyType match {
                      case ScTypePolymorphicType(internal, typeParams) =>
                        ScTypePolymorphicType(internal, typeParams ++ unresolved)
                      case _ => ScTypePolymorphicType(applyType, unresolved)
                    })
                  case _ => Right(applyType)
                }
              }
            case _ => tp
          }

          val isPolymorphic = r.element match {
            case tpo: ScTypeParametersOwner     => tpo.typeParameters.nonEmpty
            case tpo: PsiTypeParameterListOwner => tpo.getTypeParameters.nonEmpty
            case _                              => false
          }

          // the constraints from the arguments typed by `Narrow` resolve, see ResolveMode.Narrow
          val constraints =
            if (resolveMode == ResolveMode.Narrow) r.applicabilityConstraints
            else                                   ConstraintSystem.empty

          ResolvedType(actualType, isPolymorphic, isApplyDynamicNamed(r), constraints)
      }

    def argIndex(argExprs: Seq[ScExpression]) =
      if (sameInContext == null) 0
      else argExprs.indexWhere(_ == sameInContext).max(0)

    def expectedTypesForArg(invocation: MethodInvocation): Array[ParameterType] = {
      implicit val context: Context = Context(invocation)

      val argExprs = invocation.argumentExpressions
      val invoked  = invocation.getEffectiveInvokedExpr

      val resolvedTypes = invoked match {
        case ref: ScReferenceExpression =>
          mapResolves(ref.resolveWithMode(resolveMode), ref.multiType(resolveMode))
        case gen: ScGenericCall =>
          val multiType = gen.multiType(resolveMode)

          gen.multiResolve(resolveMode)
            .map(mapResolves(_, multiType))
            .getOrElse(multiType.map(ResolvedType(_)))
        case _ => Array(ResolvedType(invoked.getNonValueType(expectedType = None)))
      }

      val updatedWithExpected =
        resolvedTypes.map(
          resolved =>
            resolved.copy(
              tpe = resolved.tpe.map(invocation.updateAccordingToExpectedType)
            )
        )

      updatedWithExpected
        .filterNot(_.tpe.exists(_.equiv(Nothing)))
        .flatMap { resolvedType =>
          computeExpectedParamType(
            expr,
            resolvedType.tpe,
            invoked,
            argExprs,
            argIndex(argExprs),
            Option(invocation),
            isDynamicNamed = resolvedType.isDynamicNamed,
            stripTypeArgs  = resolvedType.isPolymorphic,
            constraints    = resolvedType.constraints,
            mode           = resolveMode
          )
        }
    }

    val result: Array[ParameterType] = sameInContext.getContext match {
      case p: ScParenthesisedExpr => expectedTypesUnwrapContextFunction(p, fromUnderscore = false)
      //see SLS[6.11]
      case b: ScBlockExpr =>
        b.resultExpression match {
          case Some(e) if b.needCheckExpectedType && e == sameInContext => expectedTypesUnwrapContextFunction(b, fromUnderscore = true)
          case _                                                        => Array.empty
        }
      //see SLS[6.16]
      case ifExpr: ScIf if ifExpr.condition.contains(sameInContext) => Array((api.Boolean, None))
      case ifExpr: ScIf if ifExpr.elseExpression.isDefined => expectedTypesUnwrapContextFunction(ifExpr, fromUnderscore = true)
      //see SLA[6.22]
      case tr @ ScTry(Some(`sameInContext`), _, _) => expectedTypesUnwrapContextFunction(tr, fromUnderscore = true)
      case wh: ScWhile if wh.condition.contains(sameInContext) => Array((api.Boolean, None))
      case _: ScWhile                                          => Array((Unit, None))
      case d: ScDo if d.condition.contains(sameInContext)      => Array((api.Boolean, None))
      case _: ScDo                                             => Array((api.Unit, None))
      case _: ScFinallyBlock                                   => Array((api.Unit, None))
      case _: ScCatchBlock                                     => Array.empty
      case te: ScThrow =>
        // Not in the SLS, but in the implementation.
        val throwableClass = ScalaClassLookup.instance(te.getProject).getCachedClass(te.resolveScope, "java.lang.Throwable")
        val throwableType = throwableClass.map(new ScDesignatorType(_)).getOrElse(Any)
        Array((throwableType, None))
      //see SLS[8.4]
      case c: ScCaseClause => c.getContext.getContext match {
        case m: ScMatch =>
          val expectedForMatch = m.expectedTypesEx()

          if (expectedForMatch.isEmpty) Array.empty
          else {
            val matchSubst = PatternTypeInference.doForMatchClause(m, c)
            expectedForMatch.map { case (tpe, elem) => (matchSubst(tpe), elem) }
          }
        case b: ScBlockExpr if b.isInCatchBlock =>
          b.getContext.getContext.asInstanceOf[ScTry].expectedTypesEx(fromUnderscore = true)
        case b: ScBlockExpr if b.isPartialFunction =>
          val expectedForPf = expectedTypesUnwrapContextFunction(b, fromUnderscore = true)

          expectedForPf.flatMap {
            case (tpe, te) => ExpectedTypePropagation.partialFunctionCaseClauseBody(c, expr, tpe).map((_, te))
          }
        case _ => Array.empty
      }
      //see SLS[6.23]
      case f: ScFunctionExpr =>
        f.expectedTypesEx(fromUnderscore = true).flatMap {
          case (tpe, _) => ExpectedTypePropagation.functionLiteralResult(f, expr, tpe).map((_, None))
        }
      case f: ScPolyFunctionExpr =>
        f.expectedTypesEx(fromUnderscore = true).flatMap {
          case (tpe, _) => ExpectedTypePropagation.polyFunctionBody(f, expr, tpe).map((_, None))
        }
      case t: ScTypedExpression if t.getLastChild.is[ScSequenceArg] =>
        t.expectedTypesEx(fromUnderscore = true)
      //SLS[6.13]
      case t: ScTypedExpression =>
        t.typeElement match {
          case Some(te) => Array((te.`type`().getOrAny, Some(te)))
          case _ => Array.empty
        }
      //SLS[6.15]
      case a: ScAssignment if a.rightExpression.getOrElse(null: ScExpression) == sameInContext =>
        a.leftExpression match {
          case ref: ScReferenceExpression if (!a.getContext.is[ScArgumentExprList] && !(
            a.getContext.is[ScInfixArgumentExpression] && a.getContext.asInstanceOf[ScInfixArgumentExpression].isCall)) ||
            ref.qualifier.isDefined ||
            ScUnderScoreSectionUtil.isUnderscore(expr) /* See SCL-3512, SCL-3525, SCL-4809, SCL-6785 */ =>
            ref.bind() match {
              case Some(ScalaResolveResult(named: PsiNamedElement, subst: ScSubstitutor)) =>
                named.nameContext match {
                  case v: ScValue =>
                    Array((subst(named.asInstanceOf[ScTypedDefinition].
                      `type`().getOrAny), v.typeElement))
                  case v: ScVariable =>
                    Array((subst(named.asInstanceOf[ScTypedDefinition].
                      `type`().getOrAny), v.typeElement))
                  case f: ScFunction if f.paramClauses.clauses.isEmpty =>
                    a.mirrorMethodCall match {
                      case Some(call) =>
                        call.args.exprs.head.expectedTypesEx(fromUnderscore = fromUnderscore)
                      case None => Array.empty
                    }
                  case p: ScParameter =>
                    //for named parameters
                    Array((subst(p.`type`().getOrAny), p.typeElement))
                  case f: PsiField =>
                    Array((subst(f.getType.toScType()), None))
                  case _ => Array.empty
                }
              case _ => Array.empty
            }
          case _: ScReferenceExpression => expectedExprTypes(a)
          case _: ScMethodCall | _: ScPrefixExpr =>
            a.mirrorMethodCall match {
              case Some(mirrorCall) => mirrorCall.args.exprs.last.expectedTypesEx(fromUnderscore = fromUnderscore)
              case _ => Array.empty
            }
          case _ => Array.empty
        }
      //method application
      case tuple: ScTuple if tuple.isCall => expectedTypesForArg(tuple.getContext.asInstanceOf[ScInfixExpr])
      case tuple: ScTuple =>
        val exprs = tuple.exprs
        val index = exprs.indexOf(sameInContext)

        if (index < 0) Array.empty
        else
          tuple.expectedTypes().toArray.flatMap { tp =>
            ExpectedTypePropagation.tupleComponent(tp, index, exprs.length).map((_, None))
          }
      case comp: ScNamedTupleExprComponent =>
        comp.namedTuple.expectedTypes().toArray.flatMap { tp =>
          ExpectedTypePropagation.namedTupleComponent(comp, Option(tp)).map((_, None))
        }
      case infix@ScInfixExpr.withAssoc(_, _, `sameInContext`) if !expr.is[ScTuple] =>
        expr match {
          case p: ScParenthesisedExpr if p.innerElement.isEmpty => return Array.empty
          case _ =>
        }
        expectedTypesForArg(infix)
      //SLS[4.1]
      case v @ ScPatternDefinition.expr(`sameInContext`)  if v.isSimple || (v.pList.patterns match { case Seq(_: ScWildcardPattern) => true; case _ => false }) =>
        declaredOrInheritedType(v)
      case v @ ScVariableDefinition.expr(`sameInContext`) if v.isSimple || (v.pList.patterns match { case Seq(_: ScWildcardPattern) => true; case _ => false }) =>
        declaredOrInheritedType(v)
      //SLS[4.6]
      case v: ScFunctionDefinition if v.body.contains(sameInContext) => declaredOrInheritedType(v)
      //default parameters
      case param: ScParameter =>
        param.typeElement match {
          case Some(_) => Array((param.`type`().getOrAny, param.typeElement))
          case _ => Array.empty
        }
      case ret: ScReturn =>
        val fun: ScFunction = PsiTreeUtil.getContextOfType(ret, true, classOf[ScFunction])
        if (fun == null) return Array.empty
        fun.returnTypeElement match {
          case Some(rte: ScTypeElement) =>
            fun.returnType match {
              case Right(rt) => Array((rt, Some(rte)))
              case _ => Array.empty
            }
          case None => Array.empty
        }
      case args: ScArgumentExprList =>
        args.getContext match {
          case mc: ScMethodCall => expectedTypesForArg(mc)
          case ctx @ (_: ScConstructorInvocation | _: ScSelfInvocation) =>
            val argExprs = args.exprs
            val argIdx = argIndex(argExprs)

            val tps = ctx match {
              case c: ScConstructorInvocation => c.multiType(c.arguments.indexOf(args), resolveMode)
              case s: ScSelfInvocation        => s.multiType(s.arguments.indexOf(args), resolveMode)
            }

            tps.flatMap(
              computeExpectedParamType(
                expr,
                _,
                expr,
                argExprs,
                argIdx
              )
            )

          case _ =>
            Array.empty
        }
      case guard: ScGuard =>
        guard.desugared flatMap { _.content } match {
          case Some(content) => content.expectedTypesEx(fromUnderscore = fromUnderscore)
          case _ => Array.empty
        }
      case b: ScBlock if ExpectedTypePropagation.isTypedAsItsContext(b) =>
        b.resultExpression match {
          case Some(e) if sameInContext == e => b.expectedTypesEx(fromUnderscore = true)
          case _ => Array.empty
        }
      case _ => Array.empty
    }

    @tailrec
    def checkIsUnderscore(expr: ScExpression): Boolean = {
      expr match {
        case p: ScParenthesisedExpr =>
          p.innerElement match {
            case Some(e) => checkIsUnderscore(e)
            case _ => false
          }
        case _ => ScUnderScoreSectionUtil.underscores(expr).nonEmpty
      }
    }

    if (fromUnderscore && checkIsUnderscore(expr))
      result.flatMap {
        case (tp, _) => ExpectedTypePropagation.underscoreFunctionBody(tp).map((_, None))
      }
    else result
  }

  /**
   * @param constraints the constraints on the type parameters of `invokedExprType`, known from the other arguments
   * @param mode        the mode `invokedExpr` was resolved in
   */
  @tailrec
  private def computeExpectedParamType(
    expr:            ScExpression,
    invokedExprType: TypeResult,
    invokedExpr:     ScExpression,
    argExprs:        Seq[ScExpression],
    idx:             Int,
    call:            Option[MethodInvocation] = None,
    forApply:        Boolean                  = false,
    isDynamicNamed:  Boolean                  = false,
    stripTypeArgs:   Boolean                  = false,
    constraints:     ConstraintSystem         = ConstraintSystem.empty,
    mode:            ResolveMode              = ResolveMode.Shape
  ): Option[ParameterType] = {
    implicit val context: Context = Context(expr)

    def fromMethodParams(
      params: Seq[Parameter],
      subst:  ScSubstitutor = ScSubstitutor.empty
    ): Option[ParameterType] = {
      val newParams =
        if (subst.isEmpty) params
        else
          params.map(
            p =>
              p.copy(
                paramType    = subst(p.paramType),
                expectedType = subst(p.expectedType)
              )
          )

      val autoTupling = newParams.length == 1 && !newParams.head.isRepeated && argExprs.length > 1

      if (autoTupling) {
        newParams.head.paramType.removeAbstracts match {
          case TupleType(args) =>
            paramTypeFromExpr(expr, paramsFromTuple(args), idx, isDynamicNamed)
          case _ => Option(Any(using expr), None)
        }
      } else paramTypeFromExpr(expr, newParams, idx, isDynamicNamed)
    }

    //returns properly substituted method type of `apply` method invocation and whether it's apply dynamic named
    def tryApplyMethod(
      internalType: ScType
    ): Option[(TypeResult, Boolean)] = {
      val applySrr =
        invokedExpr.resolveApplyOrUpdateMethod(
          invokedExpr,
          internalType,
          // apply methods are only resolved by shape, unless the expected type of a deferred argument is derived
          mode          = if (mode == ResolveMode.Narrow) ResolveMode.Narrow else ResolveMode.Shape,
          withImplicits = true
        )

      applySrr match {
        case Array(srr @ ScalaResolveResult(fun: ScFunction, s)) =>
          // The undetermined type parameters of the invoked expression are inferred together with the ones of `apply`
          val polyType        = withTypeParametersOfInvoked(internalType, fun.polymorphicType(s))
          val applyMethodType = polyType.updateTypeOfDynamicCall(srr.isDynamic)

          val updatedMethodCall =
            call
              .map(_.updateAccordingToExpectedType(applyMethodType))
              .getOrElse(applyMethodType)

          (Right(updatedMethodCall), isApplyDynamicNamed(srr)).toOption
        case _ => None
      }
    }

    val isExplicitUsingArgs = Compatibility.isExplicitUsingArgClause(argExprs)

    @tailrec
    def extractParamsFromMethodType(tpe: ScType): Seq[Parameter] = tpe match {
      case mt @ ScMethodType(retType, params, _) =>
        if (mt.hasUsingKW && !isExplicitUsingArgs) extractParamsFromMethodType(retType)
        else                                       params
      case _ => Seq.empty
    }

    /**
     * A leading using clause, whose arguments aren't given explicitly, is applied to the implicit arguments found for it,
     * since they may determine the type parameters, the parameter types of the following clauses depend on,
     * e.g. `A` in `def foo[A](using Foo[A])(fn: A => Int)`, and the types, which depend on the parameters
     * of the clause, e.g. `f.T` in `def foo(using f: Foo)(fn: f.T => Int)`.
     *
     * Note, that resolve doesn't take the implicit arguments into account (just as the compiler doesn't),
     * so they are only searched for, when the expected types of the arguments are derived.
     */
    def applyLeadingUsingClause(tpe: ScType): ScType =
      if (hasLeadingUsingClause(tpe) && !isExplicitUsingArgs)
        call.fold(tpe) {
          _.updatedWithImplicitArguments(tpe, checkExpectedType = false, updateDeep = false, isLeadingClause = true)._1
        }
      else tpe

    /**
     * In Scala 3 a function literal with missing parameter types instantiates the type parameters, which its
     * parameter types refer to, before it is typed, from the constraints of the preceding arguments, so the expected
     * types of the function literal and of the following arguments refer to the instances, see
     * [[InferUtil.ParameterOrderArgumentTyper]].
     *
     * The preceding function literals are only typed for the expected type of a function literal: the expected type
     * of another argument doesn't depend on their types (unless a type parameter, which a function literal
     * instantiates, is constrained by the result type of a preceding one), while typing them would type
     * the argument itself, see [[ResolveMode.Narrow]].
     */
    def instantiatedBefore(
      params:     Seq[Parameter],
      typeParams: Seq[TypeParameter],
      subst:      ScSubstitutor
    ): Seq[Parameter] =
      if (!expr.isInScala3File || typeParams.isEmpty) params
      else {
        val undefSubst = ScSubstitutor.bind(typeParams)(UndefinedType(_))

        def toCheck(p: Parameter): Parameter =
          p.copy(
            paramType    = undefSubst(p.paramType),
            expectedType = subst(p.paramType),
            defaultType  = p.defaultType.map(undefSubst)
          )

        val argument = argExprs.lift(idx)

        def isMatchOfArgument(argumentMatch: Compatibility.ArgumentMatch): Boolean = argumentMatch match {
          case Compatibility.ArgumentMatch.Explicit(_, _, matched, _) =>
            argument.exists {
              case assignment: ScAssignment => assignment == matched || assignment.rightExpression.contains(matched)
              case other                    => other == matched
            }
          case _ => false
        }

        val builder = Compatibility.applicabilityCheckResultBuilder(
          params.map(toCheck),
          argExprs,
          withImplicits = true,
          shapesOnly    = false
        )

        builder.parameterOrderMatches match {
          case Some(matches) if matches.exists(InferUtil.isFunctionLiteral) =>
            matches.indexWhere(isMatchOfArgument) match {
              case -1 => params
              case targetIdx =>
                val typing               = new InferUtil.ParameterOrderArgumentTyper(params, typeParams, builder, toCheck)
                val target               = matches(targetIdx)
                val typeFunctionLiterals = InferUtil.isFunctionLiteral(target)

                matches.take(targetIdx).foreach { argumentMatch =>
                  if (typeFunctionLiterals || !InferUtil.isFunctionLiteral(argumentMatch)) typing.processArgument(argumentMatch)
                  else                                                                     typing.parameterOf(argumentMatch)
                }

                params.updated(target.parameterIndex, typing.parameterOf(target))
            }
          case _ => params
        }
      }

    // If the invoked method only has leading using clauses, its type after them is the one an apply method is
    // inserted on, e.g. `foo(x => x + 1)` with `def foo[A](using Foo[A]): Bar[A]`, see mapResolves
    invokedExprType.map(applyLeadingUsingClause) match {
      case Right(mt: ScMethodType) => fromMethodParams(extractParamsFromMethodType(mt))
      case Right(tpt @ ScTypePolymorphicType(mt: ScMethodType, _)) =>
        val callPt = call.flatMap(_.expectedType()).getOrElse(Any(using expr))

        val unwrappedPt = callPt match {
          case ContextFunctionType(ret, _) => ret
          case _                           => callPt
        }

        val subst  = tpt.argsProtoTypeSubst(unwrappedPt.toOption, constraints, withTypeParameterBounds = expr.isInScala3File)
        val params = instantiatedBefore(extractParamsFromMethodType(mt), tpt.typeParameters, subst)

        fromMethodParams(params, subst)
      case Right(anotherType) if !forApply =>
        tryApplyMethod(anotherType) match {
          case Some((applyInvokedType, isApplyDynamicNamed)) =>
            computeExpectedParamType(
              expr,
              applyInvokedType,
              invokedExpr,
              argExprs,
              idx,
              forApply = true,
              isDynamicNamed = isApplyDynamicNamed,
              mode = mode
            )
          case _ => None
        }
      case _ => None
    }
  }

  private def paramTypeFromExpr(
    expr:           ScExpression,
    params:         Seq[Parameter],
    idx:            Int,
    isDynamicNamed: Boolean
  ): Option[ParameterType] = {
    import expr.elementScope

    def findByIdx(params: Seq[Parameter]): ParameterType = {
      def simple = (params(idx).paramType, typeElem(params(idx)))
      def repeated = (params.last.paramType, typeElem(params.last))

      if (idx >= params.length)
        if (params.nonEmpty && params.last.isRepeated) repeated
        else                                           (Nothing, None)
      else simple
    }

    expr match {
      case assign: ScAssignment => Some {
        if (isDynamicNamed) paramTypeForDynamicNamed(findByIdx(params))
        else paramTypeForNamed(assign, params).getOrElse(findByIdx(params))
      }
      case typedExpr: ScTypedExpression if typedExpr.isSequenceArg && params.nonEmpty =>
        params.last.paramType.wrapIntoSeqType.map((_, None))
      case _ =>
        Some(findByIdx(params))
    }
  }

  private def typeElem(parameter: Parameter): Option[ScTypeElement] = parameter.paramInCode.flatMap(_.typeElement)

  private def paramTypeForDynamicNamed(original: ParameterType): ParameterType = {
    val (tp, te) = original
    tp.removeAbstracts match {
      case TupleType(comps) if comps.length == 2 =>
        val actualArg = (comps(1), te.map {
          case t: ScTupleTypeElement if t.components.length == 2 => t.components(1)
          case t                                                 => t
        })
        actualArg
      case _ => (tp, te)
    }
  }

  private def paramTypeForNamed(assign: ScAssignment, params: Iterable[Parameter]): Option[ParameterType] = {
    val lE = assign.leftExpression
    lE match {
      case ref: ScReferenceExpression if ref.qualifier.isEmpty =>
        params
          .find(parameter => ScalaNamesUtil.equivalent(parameter.name, ref.refName))
          .map (param => (param.paramType, typeElem(param)))
      case _ => None
    }
  }

  private def paramsFromTuple(tupleArgs: Seq[ScType]): Seq[Parameter] = tupleArgs.zipWithIndex.map {
    case (tpe, index) => Parameter(tpe, isRepeated = false, index = index)
  }

  private def declaredOrInheritedType(member: ScMember): Array[ParameterType] = {
    import member.projectContext

    val declaredType = member match {
      case fun: ScFunctionDefinition if fun.returnTypeElement.isEmpty && !fun.hasAssign =>
        Some((api.Unit, None))
      case fun: ScFunction =>
        fun.returnTypeElement.flatMap(te => fun.returnType.toOption.map((_, Some(te))))
      case v: ScValueOrVariable =>
        v.typeElement.map(te => (te.`type`().getOrAny, Some(te)))
      case _ => return Array.empty
    }

    declaredType.orElse {
      inheritedType(member).map((_, None))
    }.toArray
  }

  private def inheritedType(member: ScMember): Option[ScType] = {
    //is necessary to avoid recursion
    if (member.getParent.is[ScEarlyDefinitions])
      return None

    member match {
      case fun: ScFunction => fun.definedReturnType.toOption
      case other: ScMember =>
        valSuperSignature(other).map(s => (s.namedElement, s.substitutor)) match {
          case Some((f: ScFunction, s))                => f.definedReturnType.toOption.map(s)
          case Some((Typeable(tpe), s: ScSubstitutor)) => s(tpe).toOption
          case _                                       => None
        }
    }
  }

  private def valSuperSignature(m: ScMember): Option[TermSignature] = {

    //expected type for values is not inherited from empty-parens functions
    def isParameterless(s: TermSignature) = s.namedElement match {
      case f: ScFunction                       => f.isParameterless
      case m: PsiMethod                        => !m.hasParameters
      case _: ScClassParameter                 => true
      case inNameContext(_: ScValueOrVariable) => true
      case _                                   => false
    }

    def superSignature(name: String, containingClass: PsiClass) = {
      val sigs = TypeDefinitionMembers.getSignatures(containingClass).forName(name)

      sigs.nodesIterator.collectFirst {
        case node if node.info.paramLength == 0 =>
          node.primarySuper.map(_.info).filter(isParameterless)
      }.flatten
    }

    val maybeName = m match {
      case v: ScValueOrVariable                     => v.declaredNames.headOption
      case cp: ScClassParameter if cp.isClassMember => Some(cp.name)
      case _                                        => None
    }

    for {
      name            <- maybeName
      containingClass <- m.containingClass.toOption
      signature       <- superSignature(name, containingClass)
    } yield {
      signature
    }
  }

}

private object ExpectedTypesImpl {
  private sealed trait Arity { def matches(arity: Int): Boolean }
  private object Arity {
    final case class TuplePattern(subpatterns: Int) extends Arity {
      override def matches(arity: Int): Boolean = subpatterns == arity || arity == 1
    }

    final case class FunctionLiteral(arity: Int) extends Arity {
      override def matches(arity: Int): Boolean = this.arity == arity
    }

    case object NotAFunction extends Arity { override def matches(arity: Int): Boolean = true }
  }

  /**
   * The type of an invoked expression, the expected types of the arguments are derived from.
   *
   * @param constraints the constraints on the type parameters of `tpe` from the arguments typed by
   *                    [[org.jetbrains.plugins.scala.lang.resolve.ResolveMode.Narrow]] resolve
   */
  private final case class ResolvedType(
    tpe:            TypeResult,
    isPolymorphic:  Boolean          = false,
    isDynamicNamed: Boolean          = false,
    constraints:    ConstraintSystem = ConstraintSystem.empty
  )

  private def hasLeadingUsingClause(tpe: ScType): Boolean = tpe match {
    case ScTypePolymorphicType(mt: ScMethodType, _) => mt.hasUsingKW
    case mt: ScMethodType                           => mt.hasUsingKW
    case _                                          => false
  }

  /**
   * @return true, if `argument` is a deferred argument in Scala 3, see [[org.jetbrains.plugins.scala.lang.resolve.ResolveMode.Narrow]]
   */
  private def isDeferredArgument(argument: PsiElement): Boolean = argument match {
    case expression: ScExpression => expression.isInScala3File && ResolveMode.isDeferred(expression)
    case _                        => false
  }

  implicit class ScMethodCallEx(private val invocation: MethodInvocation) extends AnyVal {
    /**
     * Scala 3 disregards the expected type, if the result type can't conform to it, e.g. within the bounds of the type
     * parameters (see `constrainResult` in `Application.init` in dotty's `Applications`), as the invocation itself is
     * typed again without the expected type then, see [[MethodInvocationImpl]].
     */
    def updateAccordingToExpectedType(`type`: ScType): ScType = {
      def update(canThrowSCE: Boolean): ScType =
        InferUtil.updateAccordingToExpectedType(
          `type`,
          filterTypeParams = false,
          invocation.expectedType().map(ScTypePolymorphicType.withContravariantAbstractsLowered),
          invocation,
          canThrowSCE
        )

      if (invocation.isInScala3File)
        try update(canThrowSCE = true)
        catch { case _: InferUtil.SafeCheckException => `type` }
      else update(canThrowSCE = false)
    }
  }
}
