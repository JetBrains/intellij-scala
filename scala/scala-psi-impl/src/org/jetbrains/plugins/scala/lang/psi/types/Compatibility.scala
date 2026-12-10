package org.jetbrains.plugins.scala.lang.psi.types

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.progress.ProgressManager
import com.intellij.psi._
import org.jetbrains.annotations.TestOnly
import org.jetbrains.plugins.scala.caches.{BlockModificationTracker, cachedWithRecursionGuard}
import org.jetbrains.plugins.scala.extensions._
import org.jetbrains.plugins.scala.lang.lexer.ScalaTokenType
import org.jetbrains.plugins.scala.lang.psi.ScalaPsiUtil.MethodValueExtractor
import org.jetbrains.plugins.scala.lang.psi.api.InferUtil
import org.jetbrains.plugins.scala.lang.psi.api.InferUtil.{ImplicitArgumentsClause, SafeCheckException, extractImplicitParameterType}
import org.jetbrains.plugins.scala.lang.psi.api.base.{ConstructorInvocationLike, JavaConstructor, ScConstructorInvocation, ScMethodLike, ScPrimaryConstructor}
import org.jetbrains.plugins.scala.lang.psi.api.expr.ScExpression.ExpressionTypeResult
import org.jetbrains.plugins.scala.lang.psi.api.expr._
import org.jetbrains.plugins.scala.lang.psi.api.statements.params.{ScParameter, ScParameterClause, TypeParamIdOwner}
import org.jetbrains.plugins.scala.lang.psi.api.statements.{ScFunction, ScFunctionExt, ScTypeAliasDefinition}
import org.jetbrains.plugins.scala.lang.psi.api.toplevel.ScTypeParametersOwner
import org.jetbrains.plugins.scala.lang.psi.impl.base.types.ScSimpleTypeElementImpl
import org.jetbrains.plugins.scala.lang.psi.impl.toplevel.synthetic.ScSyntheticFunction
import org.jetbrains.plugins.scala.lang.psi.implicits.ImplicitCollector
import org.jetbrains.plugins.scala.lang.psi.types.api.designator.{ScDesignatorType, ScProjectionType}
import org.jetbrains.plugins.scala.lang.psi.types.api.{FunctionType, NamedTupleType, TupleType, TypeParameter, UndefinedType, Unit}
import org.jetbrains.plugins.scala.lang.psi.types.nonvalue.{Parameter, ScMethodType, ScTypePolymorphicType}
import org.jetbrains.plugins.scala.lang.psi.types.recursiveUpdate.AfterUpdate.{ProcessSubtypes, ReplaceWith}
import org.jetbrains.plugins.scala.lang.psi.types.recursiveUpdate.ScSubstitutor
import org.jetbrains.plugins.scala.lang.psi.types.result._
import org.jetbrains.plugins.scala.lang.psi.{ElementScope, ScalaPsiBundle, ScalaPsiUtil}
import org.jetbrains.plugins.scala.lang.refactoring.util.ScalaNamesUtil
import org.jetbrains.plugins.scala.lang.resolve.MethodTypeProvider.PsiMethodTypeProviderExt
import org.jetbrains.plugins.scala.lang.resolve.{ResolveMode, ScalaResolveResult, ScalaResolveResultUtils}
import org.jetbrains.plugins.scala.project.{ProjectContext, ProjectPsiElementExt, ScalaLanguageLevel}
import org.jetbrains.plugins.scala.scalaMeta.QuasiquoteInferUtil
import org.jetbrains.plugins.scala.settings.ScalaApplicationSettings.{getInstance => ScalaApplicationSettings}
import org.jetbrains.plugins.scala.util.SAMUtil

import scala.annotation.tailrec
import scala.collection.mutable.ArrayBuffer

object Compatibility {
  private lazy val LOG =
    Logger.getInstance("#org.jetbrains.plugins.scala.lang.psi.types.Compatibility")

  //TODO: get rid of this workaround
  // Why we even have this hack? Tests should work same way as produciton
  @TestOnly
  var seqClass: Option[PsiClass] = None

  trait Expression {
    /**
     * Returns actual type of expression, after applying implicit conversions
     * and SAM adaptations, along with imports used in conversions.
     *
     * @param ignoreBaseTypes parameter to avoid value discarding, literal narrowing/widening,
     *                        useful for refactorings (introduce variable)
     * @param isShape         used during [[https://scala-lang.org/files/archive/spec/2.13/06-expressions.html#overloading-resolution overloading-resolution]]:<br>
     *                        The shape of an argument expression e, written shape(e), is a type that is defined as follows:
     *                        - For a function expression `(p1: T1,…,pn: Tn) => b`: `(Any ,…, Any) => shape(b)`,<br>
     *                          where Any occurs n times in the argument type.
     *                        - For a pattern-matching anonymous function definition `{ case ... }`: `PartialFunction[Any, Nothing]`
     *                          (since Scala 2.13)
     *                        - For a named argument `n = e`: `shape(e)`
     *                        - For all other expressions: `Nothing`
     *
     */
    def getTypeAfterImplicitConversion(
      checkImplicits:  Boolean,
      isShape:         Boolean,
      expectedOption:  Option[ScType],
      ignoreBaseTypes: Boolean = false,
      fromUnderscore:  Boolean = false
    ): ExpressionTypeResult
  }

  object Expression {
    def apply(
      tpe: ScType,
      place: Option[PsiElement] = None
    )(implicit
      projectContext: ProjectContext,
      context: Context
    ): Expression = OfType(tpe, place)

    def apply(tpe: ScType, place: PsiElement)(implicit projectContext: ProjectContext, context: Context): Expression =
      apply(tpe, Option(place))

    def unapply(e: Expression): Option[ScExpression] = e match {
      case e: ScExpression => Option(e)
      case _ => None
    }

    final case class OfType(tpe: ScType, place: Option[PsiElement])(implicit projectContext: ProjectContext, context: Context) extends Expression {
      private def default: ExpressionTypeResult = ExpressionTypeResult(Right(tpe))

      override def getTypeAfterImplicitConversion(
        checkImplicits: Boolean,
        isShape: Boolean,
        expectedOption: Option[ScType],
        ignoreBaseTypes: Boolean,
        fromUnderscore: Boolean
      ): ExpressionTypeResult =
        place.fold(default) { e =>
          if (isShape) ExpressionTypeResult(Right(api.Nothing))
          else if (!checkImplicits) default
          else
            cachedWithRecursionGuard(
              "getTypeAfterImplicitConversion",
              e,
              default,
              BlockModificationTracker(e),
              (e, tpe, expectedOption)
            ) {
              expectedOption.collect {
                case etpe if !tpe.conforms(etpe) =>
                  val adapted = e.tryAdaptTypeToSAM(
                    tpe,
                    etpe,
                    fromUnderscore = false,
                    checkResolve = false,
                    checkImplicits = checkImplicits
                  )
                  adapted match {
                    case Some(result) => result.copy(samAdapted = true)
                    case None         => e.updateTypeWithImplicitConversion(tpe, etpe)
                  }
              }.getOrElse(default)
            }
        }
    }
  }

  implicit class ExpressionExt(private val expr: Expression) extends AnyVal {
    def scExpressionOrNull: ScExpression = expr match {
      case e: ScExpression => e
      case _               => null
    }
  }

  implicit class PsiElementExt(private val place: PsiElement) extends AnyVal {
    private implicit def elementScope: ElementScope = ElementScope(place)
    private implicit def context: Context = Context(place)

    final def tryAdaptTypeToSAM(
      tp:             ScType,
      pt:             ScType,
      fromUnderscore: Boolean,
      checkResolve:   Boolean = true,
      checkImplicits: Boolean = false
    ): Option[ExpressionTypeResult] = {
      def expectedResult(subst: ScSubstitutor): ScExpression.ExpressionTypeResult =
        ExpressionTypeResult(Right(subst(pt)))

      def conformanceSubst(tpe: ScType, methodType: ScType): Option[ScSubstitutor] = {
        val withUndefParams = methodType.updateLeaves {
          case abs: ScAbstractType => UndefinedType(abs.typeParameter)
        }

        val conformance = tpe.conforms(withUndefParams, ConstraintSystem.empty)

        if (conformance.isLeft) None
        else
          conformance.constraints
            .substitutionBounds(canThrowSCE = false)
            .map(_.substitutor)
      }

      def checkForSAM(etaExpansionHappened: Boolean = false): Option[ExpressionTypeResult] =
        tp match {
          case FunctionType(retTpe, params) if place.isSAMEnabled =>
            SAMUtil.SAMToFunctionType(pt, place) match {
              case Some(methodType @ FunctionType(ptRetTpe, _)) =>
                val maybeSubst = conformanceSubst(tp, methodType)

                maybeSubst match {
                  case Some(subst) => Option(expectedResult(subst))
                  case None if etaExpansionHappened =>
                    if (ptRetTpe.isUnit) {
                      val newTp = FunctionType(Unit, params)
                      conformanceSubst(newTp, methodType).map(expectedResult)
                    } else if (isNumericWidening(retTpe, ptRetTpe)) {
                      val newTp = FunctionType(ptRetTpe, params)
                      conformanceSubst(newTp, methodType).map(expectedResult)
                    } else if (checkImplicits) {
                      val implicitResult@ExpressionTypeResult(Right(newRetTpe), _, _, _) =
                        updateTypeWithImplicitConversion(retTpe, ptRetTpe): @unchecked

                      if (retTpe == newRetTpe) None
                      else {
                        val newTp = FunctionType(newRetTpe, params)
                        val maybeSubst = conformanceSubst(newTp, methodType)
                        maybeSubst.map { subst =>
                          implicitResult.copy(tr = Right(subst(pt)))
                        }
                      }
                    } else None
                  case _ => None
                }
              case _ => None
            }
          case _ => None
        }

      val methodValue = new MethodValueExtractor(Option(pt))

      place match {
        case ScFunctionExpr(_, _) if fromUnderscore => checkForSAM()
        case ScUnderscoreSection.binding(ResolvesTo(param: ScParameter)) if param.isCallByNameParameter =>
          checkForSAM() // SCL-18195 `def bar(block: => Int): Foo = block _`
        case e: ScExpression if !fromUnderscore && ScalaPsiUtil.isAnonExpression(e) =>
          checkForSAM()
        case _ if !checkResolve => checkForSAM(etaExpansionHappened = true)
        case methodValue(_)     => checkForSAM(etaExpansionHappened = true)
        case _                  => None
      }
    }

    /**
     * The result type of an implicit conversion has to be ''more specific'' than the expected type,
     * which is never the case for `AnyRef`/`java.lang.Object` (and, since Scala 2.11, `AnyVal`).
     * The compiler therefore doesn't even search for a conversion in that case:
     * {{{
     *   val x: AnyRef = 1L // error: the result type of an implicit conversion must be more specific than AnyRef
     * }}}
     *
     * Just like the compiler (SI-10206) we compare the type itself instead of using conformance,
     * so that structural supertypes of `AnyRef` (e.g. `AnyRef { def foo: Int }`) are not affected.
     *
     * @see `scala.tools.nsc.typechecker.Implicits.ImplicitSearch#bestImplicit` in Scala 2
     * @see `dotty.tools.dotc.typer.Implicits#viewExists` in Scala 3
     */
    private def isTooGeneralForImplicitConversion(expectedType: ScType): Boolean = {
      val stdTypes = expectedType.projectContext.stdTypes
      expectedType match {
        case stdTypes.AnyRef   => true
        case stdTypes.AnyVal   => place.scalaLanguageLevelOrDefault >= ScalaLanguageLevel.Scala_2_11
        case _: ScCompoundType => false
        case _                 => expectedType.extractClass.exists(_.qualifiedName == CommonClassNames.JAVA_LANG_OBJECT)
      }
    }

    final def updateTypeWithImplicitConversion(
      tpe: ScType,
      expectedType: ScType
    ): ExpressionTypeResult = {
      // A .toTuple call is inserted implicitly by the compiler
      // if it encounters a named tuple, but the expected type is a regular tuple.
      // (https://github.com/scala/scala3/blob/main/docs/_docs/reference/other-new-features/named-tuples.md#pattern-matching-with-named-fields-in-general)
      val afterNTtoTConversion =
        (tpe, expectedType) match {
          case (NamedTupleType(comps), TupleType(_)) =>
            TupleType(comps.map(_._2), scala3 = true)
          case _ =>
            tpe
        }

      val fromImplicit = {
        if (isTooGeneralForImplicitConversion(expectedType)) None
        else {
          val functionType = FunctionType(expectedType, Seq(afterNTtoTConversion))

          val implicitCollector = new ImplicitCollector(
            place,
            functionType,
            functionType,
            None,
            isImplicitConversion = true
          )

          implicitCollector.collect() match {
            case Seq(res) =>
              extractImplicitParameterType(res).flatMap {
                case FunctionType(rt, Seq(_)) => Some(rt)
                case paramType =>
                  elementScope.cachedFunction1Type.flatMap { functionType =>
                    paramType.conforms(functionType, ConstraintSystem.empty) match {
                      case ConstraintSystem(substitutor) =>
                        Some(substitutor(functionType.typeArguments(1)))
                      case _ =>
                        None
                    }
                  }.filterNot(_.is[UndefinedType])
              }.map(_ -> res)
            case _ => None
          }
        }
      }

      fromImplicit match {
        case Some((mr, result)) =>
          ExpressionTypeResult(Right(mr), result.importsUsed, Some(result))
        case _ =>
          ExpressionTypeResult(Right(afterNTtoTConversion))
      }
    }
  }

  private def seqTypeFor(expr: ScTypedExpression): Option[ScType] =
    seqClass.map(clazz =>
      if (ApplicationManager.getApplication.isUnitTestMode) ScDesignatorType(clazz)
      else throw new RuntimeException("Illegal state for seqClass variable")
    ).orElse(expr.elementScope.scalaSeqType)

  def checkConformance(
    parameters:         Seq[Parameter],
    args:               Seq[Expression],
    checkWithImplicits: Boolean
  )(implicit
    context: Context
  ): ConstraintsResult = {
    val r = checkMethodApplicability(
      parameters,
      args,
      checkWithImplicits,
      shapesOnly   = false
    )

    if (r.problems.nonEmpty) ConstraintsResult.Left
    else                     r.constraints
  }

  private def clashedAssignmentsIn(args: Seq[Expression]): Seq[ScAssignment] = {
    val assignments =
      for (case Expression(assignment@ScAssignment.Named(name)) <- args)
        yield (name, assignment)

    val names = assignments.map(_._1)
    val clashedNames = names.diff(names.distinct)
    assignments.filter(p => clashedNames.contains(p._1)).map(_._2)
  }

  case class MatchedParameter(
    parameter:  Parameter,
    argument:   ScExpression,
    tpe:        ScType,
    samAdapted: Boolean = false
  )

  case class ApplicabilityCheckResult(
    problems:             Seq[ApplicabilityProblem],
    constraints:          ConstraintSystem,
    defaultParameterUsed: Boolean               = false,
    matched:              Seq[MatchedParameter] = Seq.empty
  )

  object ApplicabilityCheckResult {
    def empty: ApplicabilityCheckResult = ApplicabilityCheckResult(Seq.empty)

    def apply(problems: Seq[ApplicabilityProblem]): ApplicabilityCheckResult =
      ApplicabilityCheckResult(problems, ConstraintSystem.empty)

    def apply(problem: ApplicabilityProblem): ApplicabilityCheckResult =
      ApplicabilityCheckResult(Seq(problem), ConstraintSystem.empty)
  }

  private def collectSimpleProblems(
    args:       Seq[Expression],
    parameters: Seq[Parameter]
  ): Seq[ApplicabilityProblem] = {
    val problems = Seq.newBuilder[ApplicabilityProblem]

    args
      .foldLeft(parameters) {
        (parameters, expression) =>
          expression match {
            case a: ScAssignment if a.referenceName.nonEmpty =>
              parameters.find(_.name == a.referenceName.get) match {
                case Some(parameter) => parameters.filter(_ ne parameter)
                case None            => parameters.tail
              }
            case _ => parameters.tail
          }
      }.foreach {
        param =>
          if (!param.isRepeated && !param.isDefault) {
            problems += MissedValueParameter(param)
          }
      }

    problems.result()
  }

  private def usingKw(arg: Expression): Option[PsiElement] =
    for {
      argPsi   <- arg.scExpressionOrNull.toOption
      usingKW  <- new org.jetbrains.plugins.scala.extensions.PsiElementExt(argPsi).prevSiblingNotWhitespaceComment
      if usingKW.getNode.getElementType == ScalaTokenType.UsingKeyword
    } yield usingKW

  def isExplicitUsingArgClause(args: Seq[Expression]): Boolean =
    args.headOption.flatMap(usingKw).isDefined

  /**
   * Calculates which parameter clause corresponds to an argument clause
   * at position `argClauseIdx` (useful in presence of multiple/interleaved using clauses)
   * e.g.:
   * {{{
   *   def foo[A](using Seq[A](x: A)(using B)(using C)(d: D): Int = ???
   *   foo("123")(using newB)(d)
   * }}}
   * Which parameter clause does argument expression `d` correspond to.
   */
  def correspondingParamClause(
    paramClauses: Seq[ScParameterClause],
    argClauses:   Seq[Seq[Expression]],
    argClauseIdx: Int
  ): Option[ScParameterClause] = {
    @tailrec
    def aux(idx: Int, paramClauseIndex: Int): Int =
      if (paramClauseIndex >= paramClauses.size) -1
      else if (idx >= argClauses.size)           -1
      else {
        val argsAtIdx       = argClauses(idx)
        val isExplicitUsing = isExplicitUsingArgClause(argsAtIdx)

        val isCurrentParamClauseUsing =
          paramClauseIndex < paramClauses.size &&
            paramClauses(paramClauseIndex).hasUsingKeyword

        if (!isExplicitUsing && isCurrentParamClauseUsing)
          aux(idx, paramClauseIndex + 1)
        else if (idx >= argClauseIdx)
          paramClauseIndex
        else aux(idx + 1, paramClauseIndex + 1)
      }

    val paramClauseIdx = aux(0, 0)
    paramClauses.lift(paramClauseIdx)
  }

  /**
   * @param withImplicits            When true, try implicit conversions in case `arg.type <!:< param.type`
   * @param shapesOnly               When true, only calculate shapeTypes of argument expressions
   * @param approximateDependentsFor See [[approximateDependent()]]
   * @param argumentExpectedTypes    The expected types to type the arguments against, if they differ from the types of
   *                                 the corresponding parameters, which the arguments are still adapted to (by SAM conversion,
   *                                 implicit conversions, etc.), see [[ScExpression.getTypeAdaptedTo]].
   *                                 During overloading resolution the expected type of an argument is derived from
   *                                 the parameter types of all the alternatives, see
   *                                 [[org.jetbrains.plugins.scala.lang.resolve.processor.MethodResolveProcessor]].
   * @param deferredByShape          When true, only calculate shapeTypes of the deferred argument expressions,
   *                                 see [[org.jetbrains.plugins.scala.lang.resolve.ResolveMode.Narrow]]
   * @param untupledArguments        The function literals with several parameters, which are untupled to functions
   *                                 of a single parameter, see
   *                                 [[org.jetbrains.plugins.scala.lang.resolve.processor.MethodResolveProcessor]]
   * @param boundedTypeParameters    The type parameters, which the undefined types in the parameter types stand for,
   *                                 the bounds of which the arguments are checked against, as Scala 3 does, e.g. `""`
   *                                 doesn't conform to `A` in `def foo[A <: Int](a: A); foo("")`. The bounds include
   *                                 the constraints of the preceding argument clauses and of the expected type,
   *                                 an argument is also checked against the constraints of the arguments before it.
   */
  def checkMethodApplicability(
    parameters:               Seq[Parameter],
    args:                     Seq[Expression],
    withImplicits:            Boolean,
    shapesOnly:               Boolean,
    approximateDependentsFor: Set[ScParameter]                  = Set.empty,
    argumentExpectedTypes:    Map[ScExpression, Option[ScType]] = Map.empty,
    deferredByShape:          Boolean                           = false,
    untupledArguments:        Set[ScExpression]                 = Set.empty,
    boundedTypeParameters:    Seq[TypeParameter]                = Seq.empty
  )(implicit context: Context): ApplicabilityCheckResult = {
    val builder =
      applicabilityCheckResultBuilder(
        parameters,
        args,
        withImplicits,
        shapesOnly,
        approximateDependentsFor,
        argumentExpectedTypes,
        deferredByShape,
        untupledArguments,
        boundedTypeParameters
      )

    builder.matching match {
      case Left(problems) => builder.result(problems, defaultParameterUsed = false)
      case Right(ArgumentMatching(leadingProblems, steps, afterArguments)) =>
        // the arguments are typed in the order they are written, the first type mismatch of a sequence argument
        // or of an argument passed to the repeated parameter ends the check
        def firstMismatch(arguments: Iterator[ArgumentMatch]): Option[Seq[ApplicabilityProblem]] =
          arguments.map(argument => builder.addArgument(argument, argument.parameter)).find(_.nonEmpty)

        val problems    = ArrayBuffer.from(leadingProblems)
        val stepsIter   = steps.iterator
        var finalResult = Option.empty[ApplicabilityCheckResult]

        while (finalResult.isEmpty && stepsIter.hasNext) {
          stepsIter.next() match {
            case MatchingStep.Check(argumentProblems, argument, stopOnMismatch) =>
              problems ++= argumentProblems

              val mismatches = builder.addArgument(argument, argument.parameter)

              if (stopOnMismatch && mismatches.nonEmpty)
                finalResult = Option(builder.result(mismatches, defaultParameterUsed = false))
              else
                problems ++= mismatches
            case MatchingStep.Problem(problem) =>
              problems += problem
            case MatchingStep.Abort(problem) =>
              finalResult = Option(builder.result(Seq(problem), defaultParameterUsed = false))
          }
        }

        finalResult.getOrElse {
          if (problems.nonEmpty) builder.result(problems.toSeq, defaultParameterUsed = false)
          else afterArguments match {
            case AfterArguments.Complete =>
              builder.result(Seq.empty, defaultParameterUsed = false)
            case AfterArguments.Excess(excessProblems) =>
              builder.result(excessProblems, defaultParameterUsed = false)
            case AfterArguments.RepeatedTail(arguments) =>
              builder.result(firstMismatch(arguments.iterator).getOrElse(Seq.empty), defaultParameterUsed = false)
            case AfterArguments.Missed(missedProblems, defaultParameterUsed) =>
              builder.result(missedProblems, defaultParameterUsed)
            case AfterArguments.Defaults(defaults, defaultParameterUsed) =>
              firstMismatch(defaults.iterator) match {
                case Some(mismatch) => builder.result(mismatch, defaultParameterUsed = true)
                case None           => builder.result(Seq.empty, defaultParameterUsed)
              }
          }
        }
    }
  }

  /**
   * The bounds of `typeParams` as constraints on them, except for the trivial ones and those, which refer to
   * the type parameters.
   */
  private[types] def typeParameterBoundsConstraints(typeParams: Seq[TypeParameter]): ConstraintSystem = {
    val typeParamIds = typeParams.map(_.typeParamId).toSet

    def isUsableBound(bound: ScType): Boolean = !bound.hasRecursiveTypeParameters(typeParamIds)

    typeParams.foldLeft(ConstraintSystem.empty) { (constraints, tp) =>
      val withLower =
        if (!tp.lowerType.isNothing && isUsableBound(tp.lowerType)) constraints.withLower(tp, tp.lowerType)
        else                                                        constraints

      if (!tp.upperType.isAny && isUsableBound(tp.upperType)) withLower.withUpper(tp, tp.upperType)
      else                                                    withLower
    }
  }

  /**
   * The builder of the result of an incremental [[checkMethodApplicability]], see [[ApplicabilityCheckResultBuilder]].
   */
  def applicabilityCheckResultBuilder(
    parameters:               Seq[Parameter],
    args:                     Seq[Expression],
    withImplicits:            Boolean,
    shapesOnly:               Boolean,
    approximateDependentsFor: Set[ScParameter]                  = Set.empty,
    argumentExpectedTypes:    Map[ScExpression, Option[ScType]] = Map.empty,
    deferredByShape:          Boolean                           = false,
    untupledArguments:        Set[ScExpression]                 = Set.empty,
    boundedTypeParameters:    Seq[TypeParameter]                = Seq.empty
  )(implicit context: Context): ApplicabilityCheckResultBuilder = {
    ProgressManager.checkCanceled()

    new ApplicabilityCheckResultBuilder(
      matchArguments(parameters, args),
      withImplicits,
      shapesOnly,
      approximateDependentsFor,
      argumentExpectedTypes,
      deferredByShape,
      untupledArguments,
      boundedTypeParameters
    )
  }

  /**
   * An argument matched to a parameter, see [[ApplicabilityCheckResultBuilder]].
   */
  sealed trait ArgumentMatch {
    def parameter: Parameter

    /** The index of the parameter among the parameters of the method */
    def parameterIndex: Int
  }

  object ArgumentMatch {

    /**
     * @param seqType the type of the sequence, if `argument` is a sequence argument (`xs: _*`)
     */
    final case class Explicit(
      override val parameter:      Parameter,
      override val parameterIndex: Int,
      argument:                    Expression,
      seqType:                     Option[ScType]
    ) extends ArgumentMatch

    /**
     * The default argument of a parameter, no argument is given for.
     */
    final case class Default(
      override val parameter:      Parameter,
      override val parameterIndex: Int
    ) extends ArgumentMatch
  }

  /**
   * A mutable builder of the result of checking the applicability of a method to arguments. The arguments are matched
   * to the parameters first, without typing them, and then the matched arguments are typed and added one by one with
   * [[addArgument]], so that the parameter types may be updated in between, e.g. by the type parameters, which
   * a function literal instantiates in Scala 3, see [[InferUtil.localTypeInferenceWithApplicabilityExt]].
   *
   * [[checkMethodApplicability]] adds all the arguments in the order they are written, while Scala 3 types them in
   * the order of the parameters (see `reorder` and `matchArgs` in dotty's `Applications`), with the default arguments
   * in place, see [[parameterOrderMatches]].
   */
  final class ApplicabilityCheckResultBuilder private[Compatibility] (
    private[Compatibility] val matching: Either[Seq[ApplicabilityProblem], ArgumentMatching],
    withImplicits:                       Boolean,
    shapesOnly:                          Boolean,
    approximateDependentsFor:            Set[ScParameter],
    argumentExpectedTypes:               Map[ScExpression, Option[ScType]],
    deferredByShape:                     Boolean,
    untupledArguments:                   Set[ScExpression],
    boundedTypeParameters:               Seq[TypeParameter]
  )(implicit context: Context) {

    private var constraintAccumulator = ConstraintSystem.empty
    private val matched               = Seq.newBuilder[MatchedParameter]

    /**
     * Substitutes the parameters, which arguments are added for already, by the types of their arguments. In Scala 3
     * a parameter type may refer to a preceding parameter of the same clause, e.g. `food: animal.Food` in
     * `def feedAnimal[A <: Animal](animal: A, food: animal.Food)`, as to a parameter of a preceding clause, see
     * `withSubstitutedType` in `MethodInvocationImpl`.
     */
    private var precedingArguments = ScSubstitutor.empty

    private def addPrecedingArgument(param: Parameter, argumentType: ScType): Unit =
      if (!param.isRepeated)
        precedingArguments = precedingArguments.followed(ScSubstitutor.paramToType(Seq(param), Seq(argumentType)))

    /** The bounds of the `boundedTypeParameters` as constraints, which an argument mustn't contradict */
    private lazy val boundsConstraints: ConstraintSystem = typeParameterBoundsConstraints(boundedTypeParameters)

    /**
     * The constraints, which the next argument mustn't contradict: the bounds of the `boundedTypeParameters` together
     * with the constraints of the arguments added before it, see [[addArgument]].
     */
    private def constraintsBeforeArgument: ConstraintSystem = boundsConstraints + constraintAccumulator

    /**
     * Whether the constraints, which an argument imposes, contradict the bounds of the `boundedTypeParameters` or
     * the constraints of the arguments added before it, the argument, which introduces a contradiction, is reported,
     * e.g. `""` in `def foo[A](c: Contra[A], a: A): A = a; foo(new Contra[Int], "")`. The argument is checked against
     * the undefined type parameters, which have no bounds, so a contradiction is only found, when the constraints
     * are solved together.
     */
    private def contradictsConstraints(argumentConstraints: ConstraintSystem): Boolean =
      boundedTypeParameters.nonEmpty && {
        implicit val projectContext: ProjectContext = boundedTypeParameters.head.lowerType.projectContext

        (constraintsBeforeArgument + argumentConstraints).substitutionBounds(canThrowSCE = true).isEmpty
      }

    /**
     * `paramType` with the undefined `boundedTypeParameters` replaced by their bounds, as narrowed by
     * the [[constraintsBeforeArgument]], the type an argument contradicting them has to conform to,
     * as the compiler reports it: the upper bound, unless it is `Any`, otherwise the lower bound.
     */
    private def approximatedByBounds(paramType: ScType): ScType = {
      implicit val projectContext: ProjectContext = paramType.projectContext

      val typeParamsById = boundedTypeParameters.map(tp => tp.typeParamId -> tp).toMap
      val bounds         = constraintsBeforeArgument.substitutionBounds(canThrowSCE = false)

      def approximation(typeParam: TypeParameter): ScType = {
        val id    = typeParam.typeParamId
        val upper = bounds.flatMap(_.upperMap.get(id)).getOrElse(typeParam.upperType)
        val lower = bounds.flatMap(_.lowerMap.get(id)).getOrElse(typeParam.lowerType)

        if (upper.isAny) lower.widenIfLiteral else upper
      }

      paramType.recursiveUpdate {
        case UndefinedType(tp, _) =>
          typeParamsById.get(tp.typeParamId) match {
            case Some(typeParam) => ReplaceWith(approximation(typeParam))
            case None            => ProcessSubtypes
          }
        case _ => ProcessSubtypes
      }
    }

    /** The constraints imposed by the arguments added so far, see [[addArgument]] */
    def constraints: ConstraintSystem = constraintAccumulator

    /**
     * The matched arguments, including the default ones, in the order of the parameters, provided the arguments
     * are matched to the parameters without any problem.
     */
    lazy val parameterOrderMatches: Option[Seq[ArgumentMatch]] = matching match {
      case Right(ArgumentMatching(Nil, steps, afterArguments)) =>
        val explicit = steps.collect { case MatchingStep.Check(Nil, argument, _) => argument }

        val trailing = afterArguments match {
          case AfterArguments.Complete                => Option(Seq.empty)
          case AfterArguments.RepeatedTail(arguments) => Option(arguments)
          case AfterArguments.Defaults(defaults, _)   => Option(defaults)
          case _                                      => None
        }

        trailing.filter(_ => explicit.length == steps.length).map { trailing =>
          (explicit ++ trailing).sortBy(_.parameterIndex)
        }
      case _ => None
    }

    /**
     * Types `argumentMatch` against `parameter`, which is its parameter, possibly with an updated type.
     *
     * Note, that this updates the state of the builder: the constraints the argument imposes on the type parameters
     * are added to [[constraints]] (so that they are visible to the arguments added afterwards) and the argument is
     * added to the matched parameters of the [[result]]. Every match must therefore be added exactly once.
     *
     * @return the problems of the argument
     */
    def addArgument(argumentMatch: ArgumentMatch, parameter: Parameter): Seq[ApplicabilityProblem] = argumentMatch match {
      case ArgumentMatch.Explicit(_, _, argument, seqType) => checkExplicit(parameter, argument, seqType)
      case ArgumentMatch.Default(_, _)                     => checkDefault(parameter).toSeq
    }

    /**
     * The result of adding the matched arguments, see [[parameterOrderMatches]].
     */
    def result(problems: Seq[ApplicabilityProblem]): ApplicabilityCheckResult = {
      val defaultParameterUsed = matching match {
        case Right(ArgumentMatching(_, _, AfterArguments.Defaults(_, used))) => used
        case _                                                               => false
      }

      result(problems, defaultParameterUsed)
    }

    private[Compatibility] def result(
      problems:             Seq[ApplicabilityProblem],
      defaultParameterUsed: Boolean
    ): ApplicabilityCheckResult =
      ApplicabilityCheckResult(problems, constraintAccumulator, defaultParameterUsed, matched.result())

    private def checkExplicit(
      param:   Parameter,
      arg:     Expression,
      seqType: Option[ScType]
    ): List[ApplicabilityProblem] = {
      val paramType = precedingArguments(param.paramType)
      val pt        = seqType.fold(paramType)(ScParameterizedType(_, Seq(paramType)))
      processParamConformance(param, pt, arg, seqType)
    }

    /**
     * @param seqType the type of the sequence, if `arg` is a sequence argument (`xs: _*`)
     */
    private def processParamConformance(
      param:   Parameter,
      pt:      ScType,
      arg:     Expression,
      seqType: Option[ScType]
    ): List[ApplicabilityProblem] = {
      val adaptTo = Option(precedingArguments(param.expectedType))

      val isShape = shapesOnly || (deferredByShape && (arg match {
        case Expression(expr) => ResolveMode.isDeferred(expr)
        case _                => false
      }))

      val exprTypeResult = arg match {
        // a function literal `(p1, ..., pn) => b`, which is untupled to `x => x match { case (p1, ..., pn) => b }`,
        // has the shape of the latter
        case Expression(expr) if isShape && untupledArguments.contains(expr) =>
          import expr.{elementScope, projectContext}
          ExpressionTypeResult(Right(FunctionType((api.Nothing, Seq(api.Any)))))
        case Expression(expr) if argumentExpectedTypes.contains(expr) =>
          expr.getTypeAdaptedTo(adaptTo, withImplicits, isShape, argumentExpectedTypes(expr))
        case Expression(expr) if seqType.isDefined =>
          val expectedType = seqType.map(ScParameterizedType(_, Seq(precedingArguments(param.expectedType))))
          expr.getTypeAdaptedTo(adaptTo, withImplicits, isShape, expectedType)
        case _ =>
          arg.getTypeAfterImplicitConversion(withImplicits, isShape, adaptTo)
      }

      exprTypeResult.tr.toOption match {
        case None => Nil
        case Some(exprType) =>
          val approximatedPt = approximateDependent(pt, approximateDependentsFor).getOrElse(pt)
          val conforms = exprType.conforms(approximatedPt, ConstraintSystem.empty, checkWeak = true)
          matched += MatchedParameter(param, arg.scExpressionOrNull, exprType, exprTypeResult.samAdapted)
          if (seqType.isEmpty) addPrecedingArgument(param, exprType)

          conforms match {
            case ConstraintsResult.Left =>
              List(TypeMismatch(arg.scExpressionOrNull, pt))
            case cs: ConstraintSystem if contradictsConstraints(cs) =>
              // there is no expression for the synthetic arguments, e.g. a tuple of the arguments for auto-tupling
              val argument = arg.scExpressionOrNull
              List(
                if (argument != null) TypeMismatch(argument, approximatedByBounds(pt))
                else                  WrongTypeParameterInferred
              )
            case cs: ConstraintSystem =>
              constraintAccumulator += cs
              List.empty
          }
      }
    }

    private def checkDefault(param: Parameter): Option[ApplicabilityProblem] = {
      val paramType = precedingArguments(param.paramType)

      param.defaultType match {
        case Some(defaultTp) if defaultTp.conforms(paramType) =>
          val expr =
            param.paramInCode
              .flatMap(_.getDefaultExpression)
              .get // safe (see defaultType implementation)

          matched += MatchedParameter(param, expr, defaultTp)
          addPrecedingArgument(param, defaultTp)

          constraintAccumulator += defaultTp
            .conforms(paramType, ConstraintSystem.empty)
            .constraints

          None
        case Some(defaultTp) =>
          Option(DefaultTypeParameterMismatch(defaultTp, paramType))
        case _ =>
          None
      }
    }
  }

  /**
   * The arguments matched to the parameters, see [[matchArguments]].
   *
   * @param leadingProblems the problems, which precede the problems of the arguments
   * @param steps           the arguments in the order they are written
   * @param afterArguments  the outcome after all the arguments, which are matched to the parameters one to one
   */
  private[types] final case class ArgumentMatching(
    leadingProblems: List[ApplicabilityProblem],
    steps:           Seq[MatchingStep],
    afterArguments:  AfterArguments
  )

  private[types] sealed trait MatchingStep

  private[types] object MatchingStep {

    /**
     * Types `argument`, after reporting the `problems` of the argument. A type mismatch ends the check,
     * if `stopOnMismatch`.
     */
    final case class Check(
      problems:       List[ApplicabilityProblem],
      argument:       ArgumentMatch.Explicit,
      stopOnMismatch: Boolean
    ) extends MatchingStep

    /** Reports a problem of an argument, which isn't typed */
    final case class Problem(problem: ApplicabilityProblem) extends MatchingStep

    /** Ends the check with `problem` */
    final case class Abort(problem: ApplicabilityProblem) extends MatchingStep
  }

  private[types] sealed trait AfterArguments

  private[types] object AfterArguments {
    case object Complete extends AfterArguments

    final case class Excess(problems: Seq[ApplicabilityProblem]) extends AfterArguments

    /** The arguments after the parameters, which are passed to the repeated parameter */
    final case class RepeatedTail(arguments: Seq[ArgumentMatch.Explicit]) extends AfterArguments

    final case class Missed(problems: Seq[ApplicabilityProblem], defaultParameterUsed: Boolean) extends AfterArguments

    /** The default arguments of the parameters, no argument is given for */
    final case class Defaults(defaults: Seq[ArgumentMatch.Default], defaultParameterUsed: Boolean) extends AfterArguments
  }

  /**
   * Matches the arguments to the parameters, without typing them.
   *
   * @return the problems, which end the check before any argument is typed, or the matched arguments
   */
  private def matchArguments(
    parameters: Seq[Parameter],
    args:       Seq[Expression]
  ): Either[Seq[ApplicabilityProblem], ArgumentMatching] = {
    val clashedAssignments = clashedAssignmentsIn(args)

    if (clashedAssignments.nonEmpty) {
      return Left(clashedAssignments.map(ParameterSpecifiedMultipleTimes.apply))
    }

    //optimization:
    val hasRepeated = parameters.exists(_.isRepeated)
    val maxParams   = if (hasRepeated) scala.Int.MaxValue else parameters.length

    val excess = args.length - maxParams

    if (excess > 0) {
      val excessArguments = args.takeRight(excess).map(_.scExpressionOrNull)
      return Left(excessArguments.map(ExcessArgument.apply))
    }

    val minParams = parameters.count(p => !p.isDefault && !p.isRepeated)
    if (args.length < minParams) {
      return Left(collectSimpleProblems(args, parameters))
    }

    if (parameters.isEmpty) {
      assert(args.isEmpty, "Empty args should have been handled by the excess check above")
      return Left(Seq.empty)
    }

    var parameterIndex = 0
    var namedMode      = false //todo: optimization, when namedMode enabled, args.length <= parameters.length
    val used           = new Array[Boolean](parameters.length)
    val steps          = Seq.newBuilder[MatchingStep]

    def check(
      index:          Int,
      arg:            Expression,
      seqType:        Option[ScType],
      problems:       List[ApplicabilityProblem] = Nil,
      stopOnMismatch: Boolean                    = false
    ): MatchingStep =
      MatchingStep.Check(
        problems,
        ArgumentMatch.Explicit(
          parameters(index),
          index,
          arg,
          seqType
        ),
        stopOnMismatch
      )

    def matchUnnamedArg(arg: Expression, problems: List[ApplicabilityProblem] = Nil): Seq[MatchingStep] =
      if (namedMode) {
        problems.map(MatchingStep.Problem.apply) :+
          MatchingStep.Problem(PositionalAfterNamedArgument(arg.scExpressionOrNull))
      } else {
        val idx = used.indexOf(false)
        used(idx) = true
        Seq(check(idx, arg, None, problems))
      }

    val explicitUsingKw     = args.headOption.flatMap(usingKw)
    val isExplicitUsingArgs = explicitUsingKw.nonEmpty

    val isUsingParamClause = {
      val isInUsingClause = for {
        param    <- parameters.headOption
        psiParam <- param.paramInCode
      } yield psiParam.isInClauseWithUsing || psiParam.isInClauseWithImplicit

      isInUsingClause.getOrElse(false)
    }

    val leadingProblems =
      if (isExplicitUsingArgs && !isUsingParamClause) List(UnexpectedUsingArgClause(explicitUsingKw.get))
      else                                            Nil

    while (parameterIndex < parameters.length.min(args.length)) {
      val expressionWithSameIndex = args(parameterIndex)

      expressionWithSameIndex match {
        case Expression(expr: ScTypedExpression) if expr.isSequenceArg =>
          seqTypeFor(expr) match {
            case Some(stpe) =>
              val idx = used.indexOf(false)
              used(idx) = true
              val param = parameters(idx)

              val problems =
                if (!param.isRepeated) List(ExpansionForNonRepeatedParameter(expr))
                else                   Nil

              steps += check(idx, expr, Option(stpe), problems, stopOnMismatch = true)
            case None => steps ++= matchUnnamedArg(expr)
          }
        case Expression(assign@ScAssignment.Named(name)) =>
          val index = parameters.indexWhere { p =>
            ScalaNamesUtil.equivalent(p.name, name) ||
              p.deprecatedName.exists(ScalaNamesUtil.equivalent(_, name))
          }

          if (index == -1 || used(index)) {
            def extractExpression(assign: ScAssignment): ScExpression =
              if (ScUnderScoreSectionUtil.isUnderscoreFunction(assign))
                assign
              else
                assign.rightExpression.getOrElse(assign)

            val extracted = extractExpression(assign)

            //Named parameter case, note that assignment can also be a lambda, e.g. `foo = _`
            val problems =
              if (extracted != assign) List(WrongNamedParameterName(name))
              else                     Nil

            steps ++= matchUnnamedArg(extracted, problems)
          } else {
            used(index) = true
            val param = parameters(index)

            if (index != parameterIndex) {
              namedMode = true
            }

            assign.rightExpression match {
              case rightExpression@Some(expr: ScExpression) =>

                val maybeSeqType = rightExpression.collect {
                  case typedExpr: ScTypedExpression if typedExpr.isSequenceArg => typedExpr
                }.flatMap(seqTypeFor)

                val problems =
                  if (maybeSeqType.isDefined && !param.isRepeated) List(ExpansionForNonRepeatedParameter(expr))
                  else                                             Nil

                steps += check(index, expr, maybeSeqType, problems)
              case _ =>
                steps += MatchingStep.Abort(IncompleteCallSyntax(ScalaPsiBundle.message("assignment.missing.right.side")))
            }
          }
        case expr: Expression =>
          steps ++= matchUnnamedArg(expr)
      }
      parameterIndex = parameterIndex + 1
    }

    val afterArguments =
      if (args.length == parameters.length) AfterArguments.Complete
      else if (args.length > parameters.length) {
        if (namedMode) {
          // We cannot have repeated parameter, if we are in namedMode
          val excessiveArgs = args.drop(parameters.length).map(_.scExpressionOrNull)
          AfterArguments.Excess(excessiveArgs.map(ExcessArgument.apply))
        } else {
          assert(parameters.last.isRepeated, "This case should have been handled by excessive check above")

          val lastIndex = parameters.length - 1

          AfterArguments.RepeatedTail(
            args.drop(parameterIndex).map(ArgumentMatch.Explicit(parameters(lastIndex), lastIndex, _, None))
          )
        }
      } else if (args.length == parameters.length - 1 && !namedMode && parameters.last.isRepeated) {
        //Empty repeated parameter case:
        AfterArguments.Complete
      } else {
        val missed =
          for (
            (parameter: Parameter, b) <- parameters.zip(used)
            if !b && !parameter.isDefault
          ) yield MissedValueParameter(parameter)

        val defaultParameterUsed = parameters.zip(used).exists { case (param, bool) => !bool && param.isDefault }

        if (missed.nonEmpty) AfterArguments.Missed(missed, defaultParameterUsed)
        else {
          // Inspect types of default parameter values
          val defaults =
            parameters.zip(used).zipWithIndex.collect {
              case ((param, isUsed), index) if param.isDefault && !isUsed => ArgumentMatch.Default(param, index)
            }

          AfterArguments.Defaults(defaults, defaultParameterUsed)
        }
      }

    Right(ArgumentMatching(leadingProblems, steps.result(), afterArguments))
  }

  def toParameter(p: ScParameter, substitutor: ScSubstitutor): Parameter = {
    val tpe     = substitutor(p.`type`().getOrNothing)
    val default = p.getDefaultExpression.flatMap(_.`type`().toOption.map(substitutor))

    Parameter(
      p.name,
      p.deprecatedName,
      tpe,
      tpe,
      p.isDefaultParam,
      p.isRepeatedParameter,
      p.isCallByNameParameter,
      p.index,
      Option(p),
      default
    )
  }

  /**
   * @param argumentExpectedTypes see [[checkMethodApplicability]]
   * @param deferredByShape       see [[checkMethodApplicability]]
   * @param untupledArguments     see [[checkMethodApplicability]]
   */
  def compatible(
    srr:                   ScalaResolveResult,
    substitutor:           ScSubstitutor,
    argClauses:            Seq[Seq[Expression]],
    withImplicits:         Boolean,
    shapesOnly:            Boolean,
    ref:                   PsiElement,
    argClauseIdx:          Int                               = 0,
    argumentExpectedTypes: Map[ScExpression, Option[ScType]] = Map.empty,
    deferredByShape:       Boolean                           = false,
    untupledArguments:     Set[ScExpression]                 = Set.empty
  )(implicit context: Context): ApplicabilityCheckResult = {
    val named = srr.element
    val args  = argClauses.lift(argClauseIdx).getOrElse(Seq.empty)

    def checkParameterListConformance(
      parametersForCurrentClause: Seq[Parameter],
      allImplicitParameters:      Set[ScParameter] = Set.empty,
    ): ApplicabilityCheckResult =
      checkMethodApplicability(
        parametersForCurrentClause,
        args,
        withImplicits,
        shapesOnly,
        allImplicitParameters,
        argumentExpectedTypes,
        deferredByShape,
        untupledArguments
      )

    named match {
      case synthetic: ScSyntheticFunction =>
        val paramClauses = synthetic.paramClauses

        if (paramClauses.isEmpty || argClauseIdx > 0)
          return ApplicabilityCheckResult(DoesNotTakeParameters)

        val parameters = paramClauses(argClauseIdx).map(p =>
          p.copy(paramType = substitutor(p.paramType))
        )

        checkParameterListConformance(parameters)
      case fun: ScFunction =>
        val isDefinedOrExportedInExtension = fun.isExtensionMethod || srr.exportedInExtension.isDefined

        if (!fun.hasParameterClause && !isDefinedOrExportedInExtension) {
          if (argClauses == Seq(Seq.empty)) {
            if (fun.hasEmptyParenSuperMethod) return ApplicabilityCheckResult(Seq.empty)
            else                              return ApplicabilityCheckResult(DoesNotTakeParameters)
          } else return ApplicabilityCheckResult(DoesNotTakeParameters)
        }

        if (QuasiquoteInferUtil.isMetaQQ(fun) && ref.is[ScReferenceExpression]) {
          val params = QuasiquoteInferUtil.getMetaQQExpectedTypes(srr, ref.asInstanceOf[ScReferenceExpression])
          return checkParameterListConformance(params)
        }

        val clauses = srr.functionParamClauses

        val currentClause = correspondingParamClause(clauses, argClauses, argClauseIdx)

        currentClause match {
          case Some(clause) =>
            val parameters = clause.effectiveParameters.map(toParameter(_, substitutor))
            val allImplicitParameters =
              clauses
                .view
                .flatMap(_.effectiveParameters)
                .filter(_.isImplicit)
                .to(Set)

            checkParameterListConformance(parameters, allImplicitParameters)
          case None => ApplicabilityCheckResult(DoesNotTakeParameters)
        }
      case constructor: ScPrimaryConstructor =>
        val parameters = constructor.effectiveFirstParameterSection.map(toParameter(_, substitutor))
        checkParameterListConformance(parameters)
      case method: PsiMethod =>
        if (argClauseIdx > 0)
          return ApplicabilityCheckResult(DoesNotTakeParameters)

        val parameters = method.parameters.map(
          param =>
            Parameter(
              substitutor(param.paramType()),
              isRepeated = param.isVarArgs,
              index = -1,
              param.getName
            )
        )

        checkParameterListConformance(parameters)
      case unknown =>
        val problem = InternalApplicabilityProblem(ScalaPsiBundle.message("cannot.handle.compatibility.for", unknown))
        LOG.error(problem.toString)
        ApplicabilityCheckResult(Seq(problem))
    }
  }

  def checkConstructorApplicability(
    constrInvocation: ConstructorInvocationLike,
    cons:             PsiMethod,
    srr:              ScalaResolveResult,
    inferValueType:   Boolean = false
  )(implicit
    ctx: ProjectContext
  ): (ScType, ApplicabilityCheckResult, Seq[ImplicitArgumentsClause]) = {
    implicit val context: Context = Context(constrInvocation)

    val args = constrInvocation.arguments
    val writtenClauses = if (args.isEmpty) Seq(None) else args.map(Some(_))
    var hasExcessArgumentClause = false
    val argumentClauses: Seq[Option[ScArgumentExprList]] = cons match {
      case constructor: ScMethodLike =>
        var remaining = constructor.effectiveParameterClauses
        // Typer.adaptToArgs checks the primary constructor's original first clause,
        // including when it inserts empty applications between later using clauses.
        val canOmitEmptyClauses = constructor.is[ScPrimaryConstructor] &&
          remaining.headOption.exists(_.effectiveParameters.isEmpty)
        val applied = writtenClauses.flatMap { origin =>
          if (!origin.exists(_.isUsing))
            remaining = remaining.dropWhile(c => c.isImplicit && (origin.isEmpty || c.hasUsingKeyword))
          val omitted =
            if (canOmitEmptyClauses && origin.exists(_.isUsing))
              remaining.takeWhile(c => !c.isImplicit && c.effectiveParameters.isEmpty).size
            else 0
          remaining = remaining.drop(omitted)
          if (remaining.isEmpty && origin.isDefined)
            hasExcessArgumentClause = true
          remaining = remaining.drop(1)
          Seq.fill(omitted)(None) :+ origin
        }
        // Since Scala 2.13, constructors also auto-apply trailing empty clauses, regardless of the first clause.
        // This includes the implied final () of a constructor with only using clauses.
        val trailing =
          if (constrInvocation.scalaLanguageLevelOrDefault >= ScalaLanguageLevel.Scala_2_13 &&
            remaining.forall(c => c.isImplicit || c.effectiveParameters.isEmpty))
            remaining.count(!_.isImplicit)
          else 0
        applied ++ Seq.fill(trailing)(None)
      case _ => writtenClauses
    }
    val nonEmptyArgs: Seq[Seq[Expression]] = argumentClauses.map(_.toSeq.flatMap(_.exprs))

    def retryWithAutoTupling(
      f:      Seq[Expression] => (ScType, ApplicabilityCheckResult),
      args:   Seq[Expression],
      params: Seq[Parameter]
    ): (ScType, ApplicabilityCheckResult) = {
      val eligibleForAutoTupling: Boolean =
        args.length != 1 && params.length == 1 && !params.head.isDefault

      f(args) match {
        case res @ (_, checkRes) if eligibleForAutoTupling && checkRes.problems.nonEmpty =>
          ScalaPsiUtil
            .tupled(args, constrInvocation)
            .map(f)
            .filter(_._2.problems.isEmpty)
            .getOrElse(res)
        case other => other
      }
    }

    val isScala3 = constrInvocation.isInScala3File

    def updateWithClause(
      prevResult:  ApplicabilityCheckResult,
      tpe:         ScType,
      args:        Seq[Expression],
      canThrowSCE: Boolean
    ): (ScType, ApplicabilityCheckResult) =
      tpe match {
        case ScTypePolymorphicType(ScMethodType(retType, params, _), typeParams) =>
          retryWithAutoTupling(
            InferUtil.localTypeInferenceWithApplicabilityExt(
              retType,
              params,
              _,
              typeParams,
              canThrowSCE     = canThrowSCE,
              scala3Inference = isScala3
            ),
            args,
            params
          )
        case ScMethodType(resTpe, params, _) =>
          retryWithAutoTupling(
            args => {
              val checkRes = checkMethodApplicability(
                params,
                args,
                withImplicits = true,
                shapesOnly    = false,
              )
              (resTpe, checkRes)
            },
            args,
            params
          )
        case other => (other, prevResult)
      }

    def updateScalaConstructorType(
      scalaCons:            ScMethodLike,
      previousRes:          ApplicabilityCheckResult,
      tpe:                  ScType,
      stopBeforeLastClause: Boolean,
      clauseIdx:            Int,
      withExpected:         Boolean = false
    ): (ScType, ApplicabilityCheckResult, Seq[ImplicitArgumentsClause]) = {
      var i                   = clauseIdx
      var resTpe              = tpe
      var applicabilityRes    = previousRes
      val implicitArgsBuilder = Seq.newBuilder[ImplicitArgumentsClause]

      val paramClauses = scalaCons.effectiveParameterClauses
      val clauseBound  = nonEmptyArgs.length - (if (stopBeforeLastClause) 1 else 0)

      while (i < clauseBound) {
        val (updatedRes, clauseApplicability) = updateWithClause(
          previousRes,
          resTpe,
          nonEmptyArgs(i),
          canThrowSCE = withExpected
        )

        resTpe = updatedRes

        applicabilityRes = applicabilityRes.copy(
          constraints          = applicabilityRes.constraints + clauseApplicability.constraints,
          problems             = applicabilityRes.problems ++ clauseApplicability.problems,
          defaultParameterUsed = applicabilityRes.defaultParameterUsed || clauseApplicability.defaultParameterUsed,
          matched              = applicabilityRes.matched ++ clauseApplicability.matched
        )

        val shouldNotUpdateTrailingImplicits = {
          // Inserted empty clauses do not consume a written argument list. In particular,
          // keep a later explicit using clause available instead of inferring its arguments.
          argumentClauses.iterator.drop(i + 1).flatten.nextOption() match {
            case Some(argList) =>
              argList.isUsing || {
                val nextParamClause =
                  Compatibility.correspondingParamClause(
                    paramClauses,
                    nonEmptyArgs,
                    i + 1
                  )

                nextParamClause.exists(_.hasImplicitKeyword)
              }
            case _ => false
          }
        }

        if (!shouldNotUpdateTrailingImplicits) {
          val (updatedWithImplicits, implicitArgs) = updateTypeWithImplicitArguments(
            resTpe,
            withExpected      = withExpected,
            hasImplicitClause = true,
            isLeadingClause   = false
          )

          implicitArgsBuilder ++= implicitArgs
          resTpe                = updatedWithImplicits
        }

        i += 1
      }

      (resTpe, applicabilityRes, implicitArgsBuilder.result())
    }

    def updateWithExpected(tpe: ScType, expected: ScType): ScType = tpe match {
      case tpt: ScTypePolymorphicType =>
        InferUtil.updateAccordingToExpectedType(
          tpt,
          filterTypeParams = false,
          Option(expected),
          constrInvocation,
          canThrowSCE = true
        )
      case _ => tpe
    }

    def updateTypeWithImplicitArguments(
      tp:                ScType,
      withExpected:      Boolean,
      hasImplicitClause: Boolean,
      isLeadingClause:   Boolean,
    ): (ScType, Seq[ImplicitArgumentsClause]) = {
      val (innerRes, implicitArgs) =
        if (hasImplicitClause) {
          val (updatedTp, implicitsByClause) =
            InferUtil.updateTypeWithImplicitParameters(
              tp,
              constrInvocation,
              None,
              withExpected,
              fullInfo             = false,
              updateDeep           = !isLeadingClause,
              isLeadingClause      = isLeadingClause,
              inferAcrossClauses   = isScala3,
              followsAppliedClause = !isLeadingClause
            )

          (updatedTp, implicitsByClause)
        } else (tp, Seq.empty)

      (innerRes, implicitArgs)
    }

    def withExpectedType(tpe: ScType): ScType = {
      val expectedType = constrInvocation match {
        case consInv: ScConstructorInvocation => consInv.expectedType
        case _: ScSelfInvocation              => None
        case other                            =>
          throw new IllegalArgumentException(ScalaPsiBundle.message("unknown.constructor.invocation", other.getClass))
      }

      expectedType match {
        case Some(expected) =>
          val fromUnderscore = {
            val underscores = for {
              consInv  <- constrInvocation.asOptionOf[ScConstructorInvocation]
              template <- consInv.newTemplate
            } yield ScUnderScoreSectionUtil.underscores(template).nonEmpty

            underscores.getOrElse(false)
          }

          if (!fromUnderscore) updateWithExpected(tpe, expected)
          else expected match {
            case FunctionType(retType, _) => updateWithExpected(tpe, retType)
            case _                        => tpe //do not update res, we haven't expected type
          }
        case None => tpe
      }
    }

    def lastClauseAndImplicits(
      previousTpe:  ScType,
      previousRes:  ApplicabilityCheckResult,
      withExpected: Boolean
    ): (ScType, ApplicabilityCheckResult, Seq[ImplicitArgumentsClause]) = {
      val typeWithExpected =
        if (withExpected) withExpectedType(previousTpe)
        else              previousTpe

      cons match {
        case scalaCons: ScMethodLike =>
          val idx = Math.max(0, nonEmptyArgs.size - 1)

          updateScalaConstructorType(
            scalaCons,
            previousRes,
            typeWithExpected,
            stopBeforeLastClause = false,
            clauseIdx            = idx,
            withExpected         = withExpected
          )
        case _ =>
          val args = nonEmptyArgs.head

          val (resTpe, applicabilityRes) = updateWithClause(
            previousRes,
            typeWithExpected,
            args,
            canThrowSCE = withExpected
          )

          (resTpe, applicabilityRes, Seq.empty)
      }
    }

    val hasImplicitClause = cons match {
      case fn: ScMethodLike => fn.effectiveParameterClauses.exists(_.isImplicit)
      case _                => false
    }

    val javaConstructorTypeParameters = cons match {
      case JavaConstructor(cons) => cons.getTypeParameters.toSeq
      case _                     => Seq.empty
    }

    // the type parameters of the class, or of the type alias, the constructor is invoked via
    val typeParameters = srr.getActualElement match {
      case tp: ScTypeParametersOwner if tp.typeParameters.nonEmpty =>
        tp.typeParameters.map(TypeParameter(_))
      case ptp: PsiTypeParameterListOwner if ptp.getTypeParameters.nonEmpty =>
        (ptp.getTypeParameters.toSeq ++ javaConstructorTypeParameters).map(TypeParameter(_))
      case _ => Seq.empty
    }

    val typeArgs      = constrInvocation.typeArgList
    val typeArgsSubst = typeArgs.fold(ScSubstitutor.empty)(ScSubstitutor.bind(typeParameters, _))
    val subst         = srr.substitutor.followed(typeArgsSubst)
    val methodType    = subst(cons.methodTypeProvider(constrInvocation.elementScope).methodType())

    val consType =
      srr.getActualElement match {
        case ta: ScTypeAliasDefinition if ScalaApplicationSettings.PRECISE_TEXT =>
          val ref     = constrInvocation.asOptionOf[ScConstructorInvocation].flatMap(_.reference)

          val refType =
            ref
              .flatMap(ScSimpleTypeElementImpl.calculateReferenceType(_).toOption)
              .getOrElse(api.Nothing)

          ScSimpleTypeElementImpl.parameterizeTypeAlias(
            refType,
            ta
          )
        case _ =>
          if (typeParameters.nonEmpty) ScTypePolymorphicType(methodType, typeParameters)
          else                         methodType
      }

    val initialApplicabilityRes = ApplicabilityCheckResult(Seq.empty)

    // The compiler infers type arguments from the expected type before implicit search when the constructor
    // has only empty and implicit clauses (`ProtoTypes.constrainResult`, `normalize`).
    // E.g. `class C[A](using a: A)` is `C[A](using a: A)()`, and `val c: C[Int] = new C` is `new C[Int](using given_Int)()`,
    // but with `class D[A](using a: A)(x: Int)`, `val d: D[Int] = new D(1)` doesn't compile.
    def infersImplicitsFromExpectedType(tpe: ScType): Boolean = {
      @tailrec
      def onlyEmptyOrImplicitClauses(tpe: ScType): Boolean = tpe match {
        case ScMethodType(result, params, isImplicit) => (isImplicit || params.isEmpty) && onlyEmptyOrImplicitClauses(result)
        case _                                        => true
      }

      tpe match {
        case ScTypePolymorphicType(method: ScMethodType, _) => onlyEmptyOrImplicitClauses(method)
        case _ => false
      }
    }

    def leadingImplicits(tpe: ScType, withExpected: Boolean): (ScType, Seq[ImplicitArgumentsClause]) =
      updateTypeWithImplicitArguments(
        tpe,
        withExpected      = withExpected,
        hasImplicitClause = hasImplicitClause,
        isLeadingClause   = true
      )

    val (typeWithoutLeadingImplicits, leadingImplicitArgs) =
      if (args.headOption.exists(_.isUsing))
        (consType, Seq.empty)
      else if (infersImplicitsFromExpectedType(consType))
        try leadingImplicits(withExpectedType(consType), withExpected = true)
        catch {
          case _: SafeCheckException => leadingImplicits(consType, withExpected = false)
        }
      else
        leadingImplicits(consType, withExpected = false)

    val (tpeWithoutLast, applicabilityResWithoutLastClause, implicitArgs) = cons match {
      case scalaCons: ScMethodLike =>
        updateScalaConstructorType(
          scalaCons,
          initialApplicabilityRes,
          typeWithoutLeadingImplicits,
          stopBeforeLastClause = true,
          clauseIdx            = 0
        )
      case _ =>
        //java constructor can only have 1 parameter clause, so no need to do anything here
        (typeWithoutLeadingImplicits, ApplicabilityCheckResult(Seq.empty), Seq.empty)
    }

    val (resTpe, applicabilityRes, trailingImplicitArgs)  =
      try lastClauseAndImplicits(tpeWithoutLast, applicabilityResWithoutLastClause, withExpected = true)
      catch {
        case _: SafeCheckException =>
          lastClauseAndImplicits(tpeWithoutLast, applicabilityResWithoutLastClause, withExpected = false)
      }

    val tpe =
      if (inferValueType) resTpe.inferValueType
      else                resTpe

    val withParameterClauseProblems = cons match {
      case scalaCons: ScMethodLike =>
        val parameterClauseProblems =
          missedParameterClauseProblemsFor(
            scalaCons.effectiveParameterClauses,
            nonEmptyArgs.length,
            isConstructorInvocation = true
          ) ++ Option.when(hasExcessArgumentClause)(DoesNotTakeParameters)

        if (parameterClauseProblems.isEmpty) applicabilityRes
        else
          applicabilityRes.copy(problems = applicabilityRes.problems ++ parameterClauseProblems)
      case _ => applicabilityRes
    }

    (tpe, withParameterClauseProblems, leadingImplicitArgs ++ implicitArgs ++ trailingImplicitArgs)
  }

  def missedParameterClauseProblemsFor(
    paramClauses:            Seq[ScParameterClause],
    argClauseCount:          Int,
    isConstructorInvocation: Boolean
  ): Seq[MissedParametersClause] = {
    val implicitClauses = paramClauses.filter(_.isImplicit)
    val minParamClauses = paramClauses.length - implicitClauses.length

    val missedArgumentClauses = minParamClauses - argClauseCount
    if (missedArgumentClauses > 0) {
      val reportMissingClauses: Boolean = {
        val scalaLanguageLevel = paramClauses.headOption.map(_.scalaLanguageLevelOrDefault)
        val isBeforeScala213   = scalaLanguageLevel.exists(_ < ScalaLanguageLevel.Scala_2_13)

        if (isBeforeScala213 && isConstructorInvocation)
          true
        else
          paramClauses.drop(argClauseCount).exists(_.parameters.nonEmpty)
      }

      if (reportMissingClauses) {
        val missingClauses = paramClauses.drop(argClauseCount)
        missingClauses.map(MissedParametersClause.apply)
      } else Seq.empty
    } else Seq.empty
  }

  /** Dependency on an implicit argument is like a dependency on type parameter, thus
   * before checking implicit return type conformance we have to substitute parameter-dependent
   * types with `UndefinedType`, otherwise compatibility check is bound to fail.
   * We also have to verify (after we successfully found some implicit to be compatible)
   * that result type with argument-dependent types restored does indeed conform to `tp`.
   *
   * Upd. 19.05.2025 Same logic applies to overloading resolution with leading using clauses.
   * e.g.
   * {{{
   *   trait Foo[A] { type X }
   *   def f[A](using f: Foo[A])(using f.X)(a: f.X): f.X = ???
   *   def f(a: String): String = ???
   *   val s = f(1)
   * }}}
   * This is NOT an ambiguous overload as one might suspect,
   * first alternative is deemed applicable by the compiler.
   *
   * @param tpe Return type of implicit currently undergoing a compatibility check
   * @return `tpe` with parameter-dependent types replaced with `UndefinedType`s,
   *         and a mean of reverting this process (useful once type parameters have been inferred
   *         and dependents need to actually be updated according to argument types)
   */
  def approximateDependent(tpe: ScType, params: Set[ScParameter]): Option[ScType] = {
    var hasDependents = false

    val updated = tpe.updateRecursively {
      case original @ ScProjectionType(ScDesignatorType(p: ScParameter), _) if params.contains(p) =>
        hasDependents = true
        UndefinedType(p, original)
    }

    Option.when(hasDependents)(updated)
  }
}
