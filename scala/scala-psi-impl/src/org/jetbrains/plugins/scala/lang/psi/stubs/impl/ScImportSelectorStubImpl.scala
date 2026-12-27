package org.jetbrains.plugins.scala.lang.psi.stubs.impl

import com.intellij.psi.PsiElement
import com.intellij.psi.stubs.{StubBase, StubElement}
import com.intellij.psi.tree.IElementType
import com.intellij.util.SofterReference
import org.jetbrains.plugins.scala.lang.psi.api.base.ScStableCodeReference
import org.jetbrains.plugins.scala.lang.psi.api.toplevel.imports.ScImportSelector
import org.jetbrains.plugins.scala.lang.psi.impl.ScalaPsiFactory
import org.jetbrains.plugins.scala.lang.psi.stubs.{ScImportSelectorStub, ScStubElement}

class ScImportSelectorStubImpl(parent: StubElement[? <: PsiElement],
                               elementType: IElementType,
                               override val referenceText: Option[String],
                               override val importedName: Option[String],
                               override val aliasName: Option[String],
                               override val isAliasedImport: Boolean,
                               override val isWildcardSelector: Boolean,
                               override val isGivenSelector: Boolean,
                               override val typeText: Option[String])
  extends StubBase[ScImportSelector](parent, elementType) with ScImportSelectorStub
    with PsiOwner[ScImportSelector]
    with ScStubElement[ScImportSelector] {

  private var referenceReference: SofterReference[Option[ScStableCodeReference]] = scala.compiletime.uninitialized

  override def reference: Option[ScStableCodeReference] = {
    getFromOptionalReference(referenceReference) { context =>
      referenceText.map(ScalaPsiFactory.inContext(context).createStableReference(_))
    } (referenceReference = _)
  }
}
