package org.jetbrains.plugins.scala.lang.psi.stubs.impl

import com.intellij.psi.PsiElement
import com.intellij.psi.stubs.{StubBase, StubElement}
import com.intellij.psi.tree.IElementType
import com.intellij.util.SofterReference
import org.jetbrains.plugins.scala.lang.psi.api.base.ScConstructorInvocation
import org.jetbrains.plugins.scala.lang.psi.api.toplevel.templates.ScTemplateParents
import org.jetbrains.plugins.scala.lang.psi.impl.ScalaPsiFactory
import org.jetbrains.plugins.scala.lang.psi.stubs.{ScTemplateParentsStub, ScStubElement}

import scala.collection.immutable.ArraySeq


final class ScTemplateParentsStubImpl(
  parent:                         StubElement[? <: PsiElement],
  elementType:                    IElementType,
  override val parentClausesText: Array[String]
) extends StubBase[ScTemplateParents](parent, elementType)
    with ScTemplateParentsStub
    with PsiOwner[ScTemplateParents]
    with ScStubElement[ScTemplateParents] {

  private var constructorAndParentTypeElementsReference: SofterReference[Seq[ScConstructorInvocation]] = scala.compiletime.uninitialized

  override def parentClauses: Seq[ScConstructorInvocation] =
    getFromReference(constructorAndParentTypeElementsReference) { context =>
      val factory = ScalaPsiFactory.inContext(context)
      ArraySeq.unsafeWrapArray(parentClausesText.map(factory.createConstructorInvocation))
    } (constructorAndParentTypeElementsReference = _)
}
