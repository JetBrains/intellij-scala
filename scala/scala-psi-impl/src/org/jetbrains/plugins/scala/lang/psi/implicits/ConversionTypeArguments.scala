package org.jetbrains.plugins.scala.lang.psi.implicits

import org.jetbrains.plugins.scala.lang.psi.api.expr._
import org.jetbrains.plugins.scala.lang.psi.api.statements.params.TypeParamIdOwner
import org.jetbrains.plugins.scala.lang.psi.api.toplevel.ScTypeParametersOwner
import org.jetbrains.plugins.scala.lang.psi.types.{ScType, SelectionTypeArguments}
import org.jetbrains.plugins.scala.lang.psi.types.api.TypeParameterType
import org.jetbrains.plugins.scala.lang.psi.types.recursiveUpdate.ScSubstitutor
import org.jetbrains.plugins.scala.lang.resolve.ScalaResolveResult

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
 * `BoxOps[String | Int](box).self.add(1)` with `def self: BoxOps[T]`, see [[SelectionTypeArguments]].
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
      SelectionTypeArguments.typeArguments(
        member,
        typeParamIdsInTypeArguments(conversion) & SelectionTypeArguments.unresolvedTypeParamIds(member)
      )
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
}
