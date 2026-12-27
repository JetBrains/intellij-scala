package org.jetbrains.plugins.scala.lang.psi.stubs.impl

import org.jetbrains.plugins.scala.lang.psi.impl.ScalaPsiFactory
import org.jetbrains.plugins.scala.lang.psi.stubs.ScStubElement
import com.intellij.psi.PsiElement
import com.intellij.util.SofterReference
import org.jetbrains.plugins.scala.lang.psi.api.expr.ScExpression

trait ScExpressionOwnerStub[E <: PsiElement] extends ScStubElement[E] with PsiOwner[E] {

  def bodyText: Option[String]

  private[impl] var expressionElementReference: SofterReference[Option[ScExpression]] = scala.compiletime.uninitialized

  def bodyExpression: Option[ScExpression] = {
    getFromOptionalReference(expressionElementReference) { context =>
      bodyText.map(ScalaPsiFactory.inContext(context).createExpression(_))
    } (expressionElementReference = _)
  }
}
