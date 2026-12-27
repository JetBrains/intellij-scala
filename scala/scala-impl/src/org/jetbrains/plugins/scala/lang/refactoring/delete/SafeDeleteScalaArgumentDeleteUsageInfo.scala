package org.jetbrains.plugins.scala.lang.refactoring.delete

import com.intellij.psi.PsiElement
import com.intellij.refactoring.safeDelete.usageInfo.SafeDeleteReferenceJavaDeleteUsageInfo
import org.jetbrains.plugins.scala.extensions.{Parent, _}
import org.jetbrains.plugins.scala.lang.psi.api.expr.{ScInfixExpr, ScMethodCall}
import org.jetbrains.plugins.scala.lang.psi.impl.ScalaPsiFactory


class SafeDeleteScalaArgumentDeleteUsageInfo(element: PsiElement, referencedElement: PsiElement, isSafeDelete: Boolean)
  extends SafeDeleteReferenceJavaDeleteUsageInfo(element, referencedElement, isSafeDelete) {

  override def deleteElement(): Unit = if (isSafeDelete) {
    val element = getElement
    element match {
      case Parent(infix@ScInfixExpr(_, _, `element`)) =>
        infix
          .replace(ScalaPsiFactory.inPlaceOf(infix).createEquivalentMethodCall(infix))
          .asOptionOf[ScMethodCall]
          .flatMap(_.argumentExpressions.headOption)
          .foreach { arg =>
            val inner = new SafeDeleteScalaArgumentDeleteUsageInfo(arg, findReferencedElement, isSafeDelete = true)
            inner.deleteElement()
          }

      case _ =>
        super.deleteElement()
    }

  }
}
