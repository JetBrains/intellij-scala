package org.jetbrains.plugins.scala.lang.psi.impl.expr

import com.intellij.lang.ASTNode
import com.intellij.psi.util.PsiTreeUtil.{getContextOfType, isContextAncestor}
import org.jetbrains.plugins.scala.extensions._
import org.jetbrains.plugins.scala.lang.psi.ScalaPsiBundle
import org.jetbrains.plugins.scala.lang.psi.api.base.ScStableCodeReference
import org.jetbrains.plugins.scala.lang.psi.api.base.patterns.ScStableReferencePattern
import org.jetbrains.plugins.scala.lang.psi.api.expr._
import org.jetbrains.plugins.scala.lang.psi.api.toplevel.templates.ScTemplateBody
import org.jetbrains.plugins.scala.lang.psi.api.toplevel.typedef.{ScTemplateDefinition, ScTypeDefinition}
import org.jetbrains.plugins.scala.lang.psi.types._
import org.jetbrains.plugins.scala.lang.psi.types.api.designator.{DesignatorOwner, ScThisType}
import org.jetbrains.plugins.scala.lang.psi.types.result._

class ScThisReferenceImpl(node: ASTNode) extends ScExpressionImplBase(node) with ScThisReference {

  protected override def innerType(expectedType: Option[ScType]): TypeResult =
    refTemplate match {
      case Some(td) =>
        ScThisReferenceImpl.getThisTypeForTypeDefinition(td, this, expectedType)
      case _ =>
        Failure(ScalaPsiBundle.message("cannot.infer.type"))
    }

  override def refTemplate: Option[ScTemplateDefinition] = reference match {
    case Some(ref) => ref.resolve() match {
      case td: ScTypeDefinition if isContextAncestor(td, ref, false) => Some(td)
      case _ => None
    }
    case None =>
      getContextOfType(this, false, classOf[ScTemplateBody])
        .nullSafe
        .map(getContextOfType(_, false, classOf[ScTemplateDefinition]))
        .toOption
  }

  override def toString: String = "ThisReference"
}

object ScThisReferenceImpl {
  /**
   * @param expectedType the expected type of `expr`
   */
  def getThisTypeForTypeDefinition(td: ScTemplateDefinition, expr: ScExpression, expectedType: => Option[ScType]): TypeResult = {
    import td.projectContext
    implicit val context: Context = Context(expr)

    // SLS 6.5:  If the expression’s expected type is a stable type,
    // or C.this occurs as the prefix of a selection, its type is C.this.type,
    // otherwise it is the self type of class C.
    val result = expr.getContext match {
      case _: ScStableReferencePattern => ScThisType(td)
      case ref: ScStableCodeReference if ref.pathQualifier.contains(expr) => ScThisType(td)
      case referenceExpression: ScReferenceExpression if referenceExpression.qualifier.contains(expr) =>
        ScThisType(td)
      case _ => expectedType match {
        case Some(designatorOwner: DesignatorOwner) if designatorOwner.isStable =>
          ScThisType(td)
        // e.g. `Singleton & C.this.type`
        case Some(tpe @ (_: ScAndType | _: ScCompoundType)) if Widening.isSingletonBounded(tpe) =>
          ScThisType(td)
        case _ =>
          td.getTypeWithProjections(thisProjections = true)
            .map(scType => td.selfType.map(scType.glb(_))
              .getOrElse(scType)
            ) match {
              case Right(scType) => scType
              case _ => return Failure(ScalaPsiBundle.message("no.clazz.type.found"))
            }
      }
    }
    Right(result)
  }
}
