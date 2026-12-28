package org.jetbrains.plugins.scala.lang.parser.parsing.builder

import com.intellij.lang.PsiBuilder
import com.intellij.psi.impl.source.resolve.FileContextUtil.CONTAINING_FILE_KEY
import org.jetbrains.plugins.scala.project.{ScalaFeatures, ScalaFileFeatures, ScalaParsingFeatures}
import org.jetbrains.plugins.scala.{ScalaVersion, isUnitTestMode}

object ScalaPsiBuilderFactory {
  /**
   * `features` are computed lazily: computing them queries (and caches) the module of the
   * containing file, which must not happen before it's actually needed (e.g. synthetic files get their context later)
   */
  final class Settings private[ScalaPsiBuilderFactory] (
    delegate: PsiBuilder,
    isScala3: Boolean,
    presetFeatures: Option[ScalaParsingFeatures],
  ) {
    private lazy val containingFile = Option(delegate.getUserData(CONTAINING_FILE_KEY))

    lazy val features: ScalaParsingFeatures = presetFeatures.getOrElse {
      def featuresByVersion: ScalaParsingFeatures = {
        val version = if (isScala3) ScalaVersion.Latest.Scala_3_5 else ScalaVersion.Latest.Scala_2_13
        ScalaFeatures.onlyByVersion(version)
      }

      containingFile
        .flatMap(ScalaFileFeatures.instance.features)
        .getOrElse(featuresByVersion)
    }

    val allowTrailingCommaByDefault: Boolean = isUnitTestMode && !ScalaFileFeatures.enableFeaturesCheckInTests
  }

  def settings(
    delegate: PsiBuilder,
    isScala3: Boolean,
    presetFeatures: Option[ScalaParsingFeatures] = None,
  ): Settings =
    new Settings(delegate, isScala3, presetFeatures)

  def create(
    delegate: PsiBuilder,
    isScala3: Boolean,
    presetFeatures: Option[ScalaParsingFeatures] = None,
  ): ScalaPsiBuilderImpl = {
    val settings = this.settings(delegate, isScala3, presetFeatures)

    new ScalaPsiBuilderImpl(
      delegate,
      isScala3,
      settings.features,
      settings.allowTrailingCommaByDefault,
    )
  }
}
