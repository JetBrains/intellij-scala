package org.jetbrains.plugins.scala.lang.psi.types

import com.intellij.psi.{PsiTypeParameter, PsiTypeParameterListOwner}
import org.jetbrains.plugins.scala.caches.{BlockModificationTracker, cachedInUserData}
import org.jetbrains.plugins.scala.extensions.{ObjectExt, PsiNamedElementExt}
import org.jetbrains.plugins.scala.lang.psi.api.expr.ScExpression
import org.jetbrains.plugins.scala.lang.psi.api.statements.params.{ScTypeParam, TypeParamIdOwner}
import org.jetbrains.plugins.scala.lang.psi.api.toplevel.ScTypeParametersOwner
import org.jetbrains.plugins.scala.lang.psi.light.DummyLightTypeParam
import org.jetbrains.plugins.scala.lang.psi.types.api.{TypeParameter, TypeParameterType}
import org.jetbrains.plugins.scala.lang.psi.types.nonvalue.ScTypePolymorphicType
import org.jetbrains.plugins.scala.lang.psi.types.recursiveUpdate.ScSubstitutor
import org.jetbrains.plugins.scala.project.ProjectContext

import java.util.concurrent.ConcurrentHashMap

/**
 * The uninstantiated type parameters of the type of a qualifier, which are type parameters of the selected member
 * in Scala 3 (see `processQualifier` in `ReferenceExpressionResolver` and `getPrevTypeInfoParams`), renamed to fresh
 * ones.
 *
 * In the compiler they are type variables of the application, which is the qualifier, so they are distinct from the
 * type parameters of the member, even if the member is the same method, e.g. the `B` of the two `map` in
 * {{{
 *   Set(1).map(_ + 1).map(_.toString)
 * }}}
 * `Set` is invariant, so the type of `Set(1).map(_ + 1)` is `[B >: Int] Set[B]` (see `withNarrowedTypeParameters` in
 * `InferUtil`). Without renaming, the `B` of the outer `map` would be the `B` of the inner one, which is `Int`.
 *
 * As in [[OpenTypeVariables]], a fresh type parameter is distinct for each qualifier, but it is the same for every
 * type of the same qualifier, so that the type of the selected member and its unresolved type parameters agree.
 */
object QualifierTypeParameters {

  /** A fresh type parameter, which stands for `original`, so it has the owner, the index and the variance of it */
  private final class QualifierTypeParam(original: PsiTypeParameter)(implicit pc: ProjectContext)
    extends DummyLightTypeParam(original.name) {

    override def getOwner: PsiTypeParameterListOwner = original.getOwner

    override def owner: ScTypeParametersOwner = original match {
      case typeParam: ScTypeParam => typeParam.owner
      case _                      => super.owner
    }

    override def getIndex: Int = original.getIndex

    override def isCovariant: Boolean = original.asOptionOf[ScTypeParam].exists(_.isCovariant)

    override def isContravariant: Boolean = original.asOptionOf[ScTypeParam].exists(_.isContravariant)
  }

  /** `tpe`, the polymorphic type of `qualifier`, with its type parameters renamed to the fresh ones of `qualifier` */
  def renamed(qualifier: ScExpression, tpe: ScTypePolymorphicType): ScTypePolymorphicType = {
    val typeParameters = tpe.typeParameters

    if (typeParameters.isEmpty) tpe
    else {
      implicit val projectContext: ProjectContext = qualifier.projectContext

      val fresh = typeParameters.map(freshTypeParam(qualifier, _))

      // the bounds may refer to the other type parameters, which are renamed as well
      val withOldBounds = typeParameters.lazyZip(fresh).map { (tp, psi) =>
        TypeParameter(psi, tp.typeParameters, tp.lowerType, tp.upperType)
      }
      val inBounds = ScSubstitutor.bind(typeParameters, withOldBounds.map(TypeParameterType(_)))

      val renamedTypeParameters = typeParameters.lazyZip(fresh).map { (tp, psi) =>
        TypeParameter(psi, tp.typeParameters, inBounds(tp.lowerType), inBounds(tp.upperType))
      }
      val substitutor = ScSubstitutor.bind(typeParameters, renamedTypeParameters.map(TypeParameterType(_)))

      ScTypePolymorphicType(substitutor(tpe.internalType), renamedTypeParameters)
    }
  }

  /** Whether `typeParameter` is a fresh type parameter of a qualifier, see [[renamed]] */
  def isRenamed(typeParameter: TypeParameter): Boolean = typeParameter.psiTypeParameter.isInstanceOf[QualifierTypeParam]

  /** The id of the fresh type parameter of `qualifier` for the type parameter with `id`, if it's renamed, see [[renamed]] */
  def renamedId(qualifier: ScExpression, id: Long): Option[Long] =
    Option(freshTypeParams(qualifier).get(id)).map(_.typeParamId)

  private def freshTypeParam(qualifier: ScExpression, typeParameter: TypeParameter)
                            (implicit projectContext: ProjectContext): QualifierTypeParam =
    freshTypeParams(qualifier).computeIfAbsent(typeParameter.typeParamId, _ => new QualifierTypeParam(typeParameter.psiTypeParameter))

  private def freshTypeParams(qualifier: ScExpression): ConcurrentHashMap[Long, QualifierTypeParam] =
    cachedInUserData("QualifierTypeParameters.freshTypeParams", qualifier, BlockModificationTracker(qualifier)) {
      new ConcurrentHashMap[Long, QualifierTypeParam]()
    }
}
