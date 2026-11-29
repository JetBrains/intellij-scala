package org.jetbrains.plugins.scala.lang.psi.types

import org.jetbrains.plugins.scala.extensions.PsiElementExt
import org.jetbrains.plugins.scala.lang.psi.api.InferUtil
import org.jetbrains.plugins.scala.lang.psi.api.expr._
import org.jetbrains.plugins.scala.lang.psi.api.statements.params.TypeParamIdOwner
import org.jetbrains.plugins.scala.lang.psi.types.api.{TypeParameter, TypeParameterType, UndefinedType}
import org.jetbrains.plugins.scala.lang.psi.types.nonvalue.ScTypePolymorphicType

import scala.annotation.tailrec
import scala.collection.immutable.LongMap

/**
 * The type arguments, which the selection on a qualifier infers for the type parameters, which the type of the qualifier
 * leaves uninstantiated in Scala 3, see [[QualifierTypeParameters]].
 *
 * E.g. the compiler writes `make[Int | String](1).put("")` with `def make[A](a: A): Inv[A]` and
 * `class Inv[A] { def put(x: A): Inv[A] }`: the type of `make(1)` is `[A >: Int] Inv[A]`, and the application of
 * `put` infers `A`. If that application is the qualifier of a selection again, the type parameters, which its result
 * leaves uninstantiated, are inferred by that selection in turn, e.g. `make[Int | String](1).self.put("")` with
 * `def self: Inv[A]`.
 */
object SelectionTypeArguments {

  /**
   * @param qualifier the qualifier of a selection, possibly in parentheses, or the operand of an operation, which is
   *                  selected on it
   * @param ids       the ids of the type parameters, which the type of `qualifier` leaves uninstantiated
   * @return the type arguments, which the application of the selected member infers for the type parameters with `ids`
   */
  def inferredBySelectionOn(qualifier: ScExpression, ids: Set[Long]): LongMap[ScType] =
    if (ids.isEmpty) LongMap.empty
    else selectionOn(qualifier).fold(LongMap.empty[ScType]) { case (selected, selectionQualifier) =>
      // resolving the selected member renames the type parameters of its qualifier, see QualifierTypeParameters
      val renamedIds = ids.map(id => id -> QualifierTypeParameters.renamedId(selectionQualifier, id).getOrElse(id))
      val inferred   = typeArguments(selected, renamedIds.map(_._2) & unresolvedTypeParamIds(selected))

      LongMap.from(renamedIds.collect { case (id, renamed) if inferred.contains(renamed) => id -> inferred(renamed) })
    }

  /**
   * The type arguments, which the application of `reference` infers for the type parameters with `ids`, which are
   * among its unresolved type parameters
   */
  def typeArguments(reference: ScReferenceExpression, ids: Set[Long]): LongMap[ScType] =
    if (ids.isEmpty) LongMap.empty
    else {
      val (application, invocations) = applicationOf(reference)

      val fromSelection = inferredBySelectionOn(application, ids)
      val notSelected   = ids -- fromSelection.keySet

      // a type parameter is matched by the invocation, which instantiates it, see `matchedTypeParameters` of MethodInvocation
      val fromInvocations = LongMap.from(invocations.flatMap(_.matchedTypeParameters).collect {
        case (tpe, typeParam) if notSelected(typeParam.typeParamId) && !isItself(tpe, typeParam) =>
          typeParam.typeParamId -> tpe
      })

      typeArgumentsOfReference(reference, notSelected -- fromInvocations.keySet) ++ fromInvocations ++ fromSelection
    }

  /** The ids of the unresolved type parameters of the member, which `reference` resolves to */
  def unresolvedTypeParamIds(reference: ScReferenceExpression): Set[Long] = reference.bind() match {
    case Some(result) => result.unresolvedTypeParameters.getOrElse(Seq.empty).map(_.typeParamId).toSet
    case None         => Set.empty
  }

  /**
   * The member selected on `expression`, possibly in parentheses, or the operation, which `expression` is the operand of,
   * with its qualifier, i.e. `expression` or the parentheses
   */
  @tailrec
  private def selectionOn(expression: ScExpression): Option[(ScReferenceExpression, ScExpression)] = expression.getContext match {
    case parenthesised: ScParenthesisedExpr                                           => selectionOn(parenthesised)
    case reference: ScReferenceExpression if reference.qualifier.contains(expression) => Some((reference, expression))
    case sugarCall: ScSugarCallExpr if sugarCall.getBaseExpr == expression            => Some((sugarCall.operation, expression))
    case _                                                                            => None
  }

  /** A missing constraint leaves the type parameter itself */
  private def isItself(tpe: ScType, typeParam: TypeParameter): Boolean = tpe match {
    case tpt: TypeParameterType => tpt.typeParameter.typeParamId == typeParam.typeParamId
    case _                      => false
  }

  /**
   * The outermost application of `reference`, with the invocations, which apply it, from the innermost one,
   * e.g. `f[Int](a)(b)` with `f[Int](a)` and `f[Int](a)(b)` for `f`
   */
  private def applicationOf(reference: ScReferenceExpression): (ScExpression, List[MethodInvocation]) = {
    @tailrec
    def loop(expression: ScExpression, invocations: List[MethodInvocation]): (ScExpression, List[MethodInvocation]) =
      expression.getContext match {
        case generic: ScGenericCall if generic.referencedExpr == expression          => loop(generic, invocations)
        case invocation: MethodInvocation if invocation.getInvokedExpr == expression => loop(invocation, invocation :: invocations)
        case _                                                                       => (expression, invocations.reverse)
      }

    loop(reference, Nil)
  }

  /**
   * The type arguments of the polymorphic type of `reference`, as the value type of it instantiates them, e.g. `toList`
   * in `box.toList` with `def toList: List[T]`, see `getTypeWithoutImplicits0` in [[ScExpression]]. For an invoked
   * reference, these are the type arguments, which the invocations don't infer.
   *
   * In Scala 3 a type parameter, which the type doesn't refer to, is instantiated to its lower bound, if it has one, and
   * to its upper bound otherwise, as the compiler instantiates a type variable, which doesn't occur in the type, see
   * `instantiateTypeVars` in `Inferencing`, e.g. `make[String]((s: String) => 1).toString()` with
   * `def make[A](f: A => Int): Inv[A]`, where `A` of the qualifier has only the upper bound `String`.
   */
  private def typeArgumentsOfReference(reference: ScReferenceExpression, ids: Set[Long]): LongMap[ScType] =
    if (ids.isEmpty) LongMap.empty
    else {
      // the type of the body of an anonymous function with placeholders, e.g. `_.toList`, rather than of the function
      val isUnderscoreFunction = ScUnderScoreSectionUtil.underscores(reference).nonEmpty
      val expectedType         = reference.expectedType(fromUnderscore = isUnderscoreFunction)

      reference.getNonValueType(fromUnderscore = isUnderscoreFunction, expectedType = expectedType).toOption
        .map(InferUtil.updateAccordingToExpectedType(_, filterTypeParams = false, expectedType, reference, canThrowSCE = false))
        .collect {
          case polymorphicType: ScTypePolymorphicType =>
            val isScala3    = reference.isInScala3File
            val substitutor = polymorphicType.polymorphicTypeSubstitutor(upperBoundOfInvariant = isScala3)
            val occurring   = typeParamIdsIn(polymorphicType.internalType)

            def instance(typeParam: TypeParameter): ScType =
              if (!isScala3 || occurring(typeParam.typeParamId)) substitutor(TypeParameterType(typeParam))
              else if (typeParam.lowerType.isNothing)            typeParam.upperType.inferValueType
              else                                               typeParam.lowerType.inferValueType

            LongMap.from(polymorphicType.typeParameters.collect {
              case typeParam if ids(typeParam.typeParamId) => typeParam.typeParamId -> instance(typeParam)
            })
        }
        .getOrElse(LongMap.empty)
    }

  /** The ids of the type parameters, which `tpe` refers to, as counted in `polymorphicTypeSubstitutor` of [[ScTypePolymorphicType]] */
  private def typeParamIdsIn(tpe: ScType): Set[Long] = {
    val ids = Set.newBuilder[Long]

    tpe.visitRecursively {
      case tpt: TypeParameterType          => ids += tpt.typeParamId
      case UndefinedType(typeParam, _)     => ids += typeParam.typeParamId
      case ScAbstractType(typeParam, _, _) => ids += typeParam.typeParamId
      case _                               =>
    }

    ids.result()
  }
}
