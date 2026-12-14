package org.jetbrains.plugins.scala.lang.formatting.settings

import com.intellij.psi.codeStyle.{CodeStyleConfigurable, CodeStyleSettings}

/**
 * Creates the Scala code style page with the scalafmt settings. The page needs the scalafmt code of the backend, see
 * [[ScalaFmtSettingsPanel]].
 */
private final class ScalaBackendCodeStyleConfigurableFactory extends ScalaCodeStyleConfigurableFactory {
  override def createConfigurable(baseSettings: CodeStyleSettings, modelSettings: CodeStyleSettings): CodeStyleConfigurable =
    new ScalaCodeStyleAbstractConfigurable(baseSettings, modelSettings)
}
