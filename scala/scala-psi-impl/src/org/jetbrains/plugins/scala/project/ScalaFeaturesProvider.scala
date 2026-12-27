package org.jetbrains.plugins.scala.project

import com.intellij.psi.{PsiElement, PsiFile}
import org.jetbrains.annotations.Nullable
import org.jetbrains.plugins.scala.extensions.PsiFileExt
import org.jetbrains.plugins.scala.project.ScalaFeatures.PsiContextFeatures

object ScalaFeaturesProvider {
  private[scala] def featuresFor(@Nullable psi: PsiElement): ScalaFeatures =
    Option(psi).flatMap(element => Option(element.getContainingFile)).map(forFile).getOrElse(ScalaFeatures.default)

  /** Resolve parser features from attached synthetic-file data, module settings, or a deterministic language fallback. */
  private def forFile(file: PsiFile): ScalaFeatures =
    ScalaFeatures.getAttachedScalaFeatures(file)
      .orElse(ScalaFileFeatures.instance.moduleFeatures(file))
      .getOrElse(if (file.isScala3File) ScalaFeatures.defaultScala3 else ScalaFeatures.default)

  def forPsiOrDefault(@Nullable psi: PsiElement): ScalaFeatures =
    PsiContextFeatures(psi, featuresFor(psi))
}
