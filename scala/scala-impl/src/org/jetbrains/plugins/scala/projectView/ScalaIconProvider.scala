package org.jetbrains.plugins.scala.projectView

import com.intellij.ide.IconProvider
import com.intellij.openapi.progress.ProgressManager
import com.intellij.psi._
import org.jetbrains.plugins.scala.lang.psi.api.ScalaFile

import javax.swing.Icon

/** Supplies icons for Scala PSI files. */
final class ScalaIconProvider extends IconProvider {

  /**
   * Selects the icon for a Scala file.
   *
   * @param element the PSI element whose icon is requested
   * @param flags the platform icon flags
   * @return the Scala file icon, or null for other PSI elements
   */
  override def getIcon(element: PsiElement, flags: Int): Icon = element match {
    case file: ScalaFile =>
      ProgressManager.checkCanceled()
      Node.iconFor(file, flags)
    case _ => null
  }
}
