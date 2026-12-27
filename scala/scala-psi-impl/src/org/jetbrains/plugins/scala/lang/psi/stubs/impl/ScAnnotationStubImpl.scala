package org.jetbrains.plugins.scala.lang.psi.stubs.impl

import com.intellij.psi.PsiElement
import com.intellij.psi.stubs.{StubBase, StubElement}
import com.intellij.psi.tree.IElementType
import com.intellij.util.SofterReference
import org.jetbrains.plugins.scala.lang.psi.api.base.types.ScTypeElement
import org.jetbrains.plugins.scala.lang.psi.api.base.{ScAnnotation, ScAnnotationExpr}
import org.jetbrains.plugins.scala.lang.psi.impl.ScalaPsiFactory
import org.jetbrains.plugins.scala.lang.psi.stubs.{ScAnnotationStub, ScStubElement}

class ScAnnotationStubImpl(parent: StubElement[? <: PsiElement],
                           elementType: IElementType,
                           override val annotationText: String,
                           override val name: Option[String])
  extends StubBase[ScAnnotation](parent, elementType) with ScAnnotationStub
    with PsiOwner[ScAnnotation]
    with ScStubElement[ScAnnotation] {

  private[impl] var annotationExprRef: SofterReference[Option[ScAnnotationExpr]] = scala.compiletime.uninitialized

  override def annotationExpr: Option[ScAnnotationExpr] = {
    getFromOptionalReference(annotationExprRef) {
      context =>
        val annotation = ScalaPsiFactory.inFileContext(context).createAnnotation(annotationText)
        val annotationExpr = annotation.annotationExpr
        annotationExpr.context = context
        Some(annotationExpr)
    } (annotationExprRef = _)

  }

  override def typeElement: Option[ScTypeElement] = annotationExpr.map(_.constructorInvocation.typeElement)
}
