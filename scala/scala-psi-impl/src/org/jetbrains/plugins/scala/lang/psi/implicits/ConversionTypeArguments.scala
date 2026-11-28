package org.jetbrains.plugins.scala.lang.psi.implicits

import org.jetbrains.plugins.scala.extensions.PsiElementExt
import org.jetbrains.plugins.scala.lang.psi.api.InferUtil
import org.jetbrains.plugins.scala.lang.psi.api.expr._
import org.jetbrains.plugins.scala.lang.psi.api.statements.params.TypeParamIdOwner
import org.jetbrains.plugins.scala.lang.psi.api.toplevel.ScTypeParametersOwner
import org.jetbrains.plugins.scala.lang.psi.types.{QualifierTypeParameters, ScType}
import org.jetbrains.plugins.scala.lang.psi.types.api.{TypeParameter, TypeParameterType}
import org.jetbrains.plugins.scala.lang.psi.types.nonvalue.ScTypePolymorphicType
import org.jetbrains.plugins.scala.lang.psi.types.recursiveUpdate.ScSubstitutor
import org.jetbrains.plugins.scala.lang.resolve.ScalaResolveResult

import scala.annotation.tailrec
import scala.collection.immutable.LongMap

/**
 * The type arguments of an implicit conversion of a qualifier, which the application of the selected member infers.
 *
 * In Scala 3 the type parameters of such a conversion, which occur non-variantly in its result type, are left
 * uninstantiated, see `conversionTypeParametersKeptOpen` in [[ExtensionConversionHelper]]. They are unresolved type
 * parameters of the selected member, so its application infers them, as the compiler does, and the substitutor of
 * the conversion leaves them as they are. E.g. for `box.add(1)` with `box: Box[String]`, `class Box[+T]` and
 * {{{
 *   implicit class BoxOps[T](box: Box[T]) { def add(t: T): BoxOps[T] = this }
 * }}}
 * the compiler writes `BoxOps[String | Int](box).add(1)`. If the application is the qualifier of a selection again,
 * the type parameters, which the result of it leaves uninstantiated, are inferred by that selection in turn, e.g.
 * `BoxOps[String | Int](box).self.add(1)` with `def self: BoxOps[T]`.
 */
object ConversionTypeArguments {

  /**
   * @param qualifier  the converted expression
   * @param conversion the implicit conversion of `qualifier`, see [[ScExpression.implicitConversion]]
   * @return `conversion` with the uninstantiated type parameters in its type arguments substituted by the type
   *         arguments, which the application of the selected member infers for them
   */
  def instantiated(qualifier: ScExpression, conversion: ScalaResolveResult): ScalaResolveResult = {
    val inferred = selectedMember(qualifier).fold(LongMap.empty[ScType]) { member =>
      typeArguments(member, typeParamIdsInTypeArguments(conversion) & unresolvedTypeParamIds(member))
    }

    if (inferred.isEmpty) conversion
    else                  conversion.copy(subst = conversion.substitutor.followed(ScSubstitutor(inferred)))
  }

  /**
   * The ids of the type parameters in the type arguments of `conversion`: its own ones, which it leaves uninstantiated,
   * and those of the converted qualifier, which its type leaves uninstantiated, e.g. `B` of `map` in
   * `setAsJavaSetConverter[B](set.map(f)).asJava`, see [[org.jetbrains.plugins.scala.lang.psi.types.QualifierTypeParameters]]
   */
  private def typeParamIdsInTypeArguments(conversion: ScalaResolveResult): Set[Long] = conversion.element match {
    case owner: ScTypeParametersOwner =>
      val ids = Set.newBuilder[Long]

      owner.typeParameters.foreach { typeParam =>
        conversion.substitutor(TypeParameterType(typeParam)).visitRecursively {
          case tpt: TypeParameterType => ids += tpt.typeParameter.typeParamId
          case _                      =>
        }
      }

      ids.result()
    case _ => Set.empty
  }

  /** The member selected on `qualifier`, which `qualifier` is converted for, see [[ScExpression.implicitConversion]] */
  private def selectedMember(qualifier: ScExpression): Option[ScReferenceExpression] = qualifier.getContext match {
    case reference: ScReferenceExpression if reference.qualifier.contains(qualifier) => Some(reference)
    case infix: ScInfixExpr if infix.getBaseExpr == qualifier                        => Some(infix.operation)
    case _                                                                           => None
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

  private def unresolvedTypeParamIds(reference: ScReferenceExpression): Set[Long] = reference.bind() match {
    case Some(result) => result.unresolvedTypeParameters.getOrElse(Seq.empty).map(_.typeParamId).toSet
    case None         => Set.empty
  }

  /**
   * The type arguments, which the application of `reference` infers for the type parameters with `ids`, which are
   * among its unresolved type parameters
   */
  private def typeArguments(reference: ScReferenceExpression, ids: Set[Long]): LongMap[ScType] =
    if (ids.isEmpty) LongMap.empty
    else {
      val (application, invocations) = applicationOf(reference)

      val fromSelection = selectionOn(application).fold(LongMap.empty[ScType]) { case (selected, selectionQualifier) =>
        // resolving the selected member renames the type parameters of its qualifier in Scala 3, see QualifierTypeParameters
        val selectedIds = unresolvedTypeParamIds(selected)
        val renamedIds  = ids.map(id => id -> QualifierTypeParameters.renamedId(selectionQualifier, id).getOrElse(id))

        val inferred = typeArguments(selected, renamedIds.map(_._2) & selectedIds)

        LongMap.from(renamedIds.collect { case (id, renamed) if inferred.contains(renamed) => id -> inferred(renamed) })
      }

      val notSelected = ids -- fromSelection.keySet

      // as in `InvocationDetails`, the type arguments, which a later argument clause infers, take precedence
      val fromInvocations = invocations.foldLeft(LongMap.empty[ScType]) { (inferred, invocation) =>
        inferred ++ invocation.matchedTypeParameters.collect {
          case (tpe, typeParam) if notSelected(typeParam.typeParamId) && !isItself(tpe, typeParam) =>
            typeParam.typeParamId -> tpe
        }
      }

      typeArgumentsOfReference(reference, notSelected -- fromInvocations.keySet) ++ fromInvocations ++ fromSelection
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
            val substitutor = polymorphicType.polymorphicTypeSubstitutor(upperBoundOfInvariant = reference.isInScala3File)

            LongMap.from(polymorphicType.typeParameters.collect {
              case typeParam if ids(typeParam.typeParamId) => typeParam.typeParamId -> substitutor(TypeParameterType(typeParam))
            })
        }
        .getOrElse(LongMap.empty)
    }
}
