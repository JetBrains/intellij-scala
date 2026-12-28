package org.jetbrains.plugins.scala.project

import com.intellij.psi.PsiFile

/** [[ScalaFileFeatures]] from the project model: the file's module, else [[ScalaFeaturePusher]] */
final class ModuleScalaFileFeatures extends ScalaFileFeatures {

  override def features(file: PsiFile): Option[ScalaParsingFeatures] =
    moduleFeatures(file).orElse(ScalaFeaturePusher.getFeatures(file))

  override def moduleFeatures(file: PsiFile): Option[ScalaFeatures] = file.module.map(_.features)
}
