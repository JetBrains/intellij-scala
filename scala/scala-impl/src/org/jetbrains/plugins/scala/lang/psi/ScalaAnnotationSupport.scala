package org.jetbrains.plugins.scala.lang.psi

import com.intellij.openapi.util.text.StringUtil
import com.intellij.psi.{PsiAnnotationSupport, PsiElement, PsiLiteral}
import org.jetbrains.plugins.scala.lang.psi.api.base.ScLiteral
import org.jetbrains.plugins.scala.lang.psi.impl.ScalaPsiFactory

class ScalaAnnotationSupport extends PsiAnnotationSupport {
  override def createLiteralValue(value: String, context: PsiElement): PsiLiteral =
    ScalaPsiFactory.inFileContext(context).createExpression("\"" + StringUtil.escapeStringCharacters(value) + "\"")
      .asInstanceOf[ScLiteral]
}
