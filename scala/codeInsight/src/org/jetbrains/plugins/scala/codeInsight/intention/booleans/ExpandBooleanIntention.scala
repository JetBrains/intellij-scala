package org.jetbrains.plugins.scala
package codeInsight
package intention
package booleans

import com.intellij.codeInsight.intention.PsiElementBaseIntentionAction
import com.intellij.codeInsight.intention.preview.IntentionPreviewUtils
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.Project
import com.intellij.psi.{PsiDocumentManager, PsiElement}
import org.jetbrains.plugins.scala.codeInsight.ScalaCodeInsightBundle
import org.jetbrains.plugins.scala.extensions._
import org.jetbrains.plugins.scala.lang.psi.ScalaPsiUtil
import org.jetbrains.plugins.scala.lang.psi.api.expr.{ScIf, ScParenthesisedExpr, ScReturn}
import org.jetbrains.plugins.scala.lang.psi.impl.ScalaPsiFactory
import org.jetbrains.plugins.scala.lang.psi.types.ScTypeExt
import org.jetbrains.plugins.scala.lang.psi.types.result.Typeable
import org.jetbrains.plugins.scala.project.{ProjectContext, ScalaFeatures, ScalaFeaturesProvider}

final class ExpandBooleanIntention extends PsiElementBaseIntentionAction {

  import ExpandBooleanIntention._

  override def isAvailable(project: Project, editor: Editor, element: PsiElement): Boolean =
    findReturnParent(element).filter { statement =>
      val range = statement.getTextRange
      val offset = editor.getCaretModel.getOffset
      range.getStartOffset <= offset && offset <= range.getEndOffset
    }.collect {
      case ScReturn(Typeable(scType)) => scType.widen.canonicalText
    }.contains("Boolean")

  override def invoke(project: Project, editor: Editor, element: PsiElement): Unit = {
    val statement =
      findReturnParent(element).filter(_.isValid) match {
        case Some(element) => element
        case None => return
      }

    val expressionText = statement match {
      case ScReturn(ScParenthesisedExpr(ElementText(text))) => text
      case ScReturn(ElementText(text)) => text
      case _ => return
    }

    val start = statement.getTextRange.getStartOffset

    IntentionPreviewUtils.write { () =>
      implicit val context: ProjectContext = project
      implicit val features: ScalaFeatures = ScalaFeaturesProvider.forPsiOrDefault(element)
      val replacementText = s"if ($expressionText) { return true } else { return false }"
      val replacement = ScalaPsiUtil.convertIfToBracelessIfNeeded(ScalaPsiFactory.inFileContext(element).withFeatures(features).createElement[ScIf](replacementText), recursive = false)
      statement.replaceExpression(replacement, removeParenthesis = true)

      editor.getCaretModel.moveToOffset(start)
      PsiDocumentManager.getInstance(project).commitDocument(editor.getDocument)
    }
  }

  override def getText: String = ScalaCodeInsightBundle.message("expand.boolean.use.to.ifelse")

  override def getFamilyName: String = ScalaCodeInsightBundle.message("family.name.expand.boolean")
}

object ExpandBooleanIntention {
  private def findReturnParent(element: PsiElement): Option[ScReturn] =
    element.parentOfType(classOf[ScReturn], strict = false)
}
