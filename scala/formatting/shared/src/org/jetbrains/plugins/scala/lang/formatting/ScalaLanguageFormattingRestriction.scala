package org.jetbrains.plugins.scala.lang.formatting

import com.intellij.lang.LanguageFormattingRestriction
import com.intellij.psi.PsiElement
import org.jetbrains.plugins.scala.lang.psi.api.ScFile
import org.jetbrains.plugins.scala.project.ScalaFileLocation

class ScalaLanguageFormattingRestriction extends LanguageFormattingRestriction {

  override def isFormatterAllowed(context: PsiElement): Boolean = true

  override def isAutoFormatAllowed(context: PsiElement): Boolean = {
    context.getContainingFile match {
      case file: ScFile if !file.isCompiled =>
        val vFile = file.getVirtualFile
        if (vFile == null) {
          true
        } else {
          ScalaFileLocation.instance.isInSourceContent(vFile, file.getProject)
        }
      case _ => true
    }
  }
}
