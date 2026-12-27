package org.jetbrains.plugins.scala.lang.scaladoc.psi.api

import com.intellij.psi.javadoc.PsiDocTagValue
import com.intellij.psi.{PsiElement, PsiNamedElement}
import org.jetbrains.plugins.scala.lang.psi.api.base.ScPolyResolvable
import org.jetbrains.plugins.scala.lang.psi.impl.ScalaPsiFactory

trait ScDocTagValue extends PsiDocTagValue with ScPolyResolvable with PsiNamedElement {

  override def setName(name: String): PsiElement = {
    replace(ScalaPsiFactory.detached(using getManager).createScalaDocTagValue(name))
    this
  }
}
