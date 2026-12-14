package org.jetbrains.plugins.scala.lang.formatting.settings

import com.intellij.application.options.{CodeStyleAbstractConfigurable, CodeStyleAbstractPanel, TabbedLanguageCodeStylePanel}
import com.intellij.openapi.application.ApplicationManager
import com.intellij.psi.codeStyle.{CodeStyleConfigurable, CodeStyleSettings}
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.plugins.scala.ScalaLanguage

/**
 * Creates the Scala page of the code style settings for [[ScalaLanguageCodeStyleSettingsProvider]].
 *
 * The default page has the common tabs of a language: indents, spaces, wrapping and blank lines. The backend part
 * overrides the service with the page that also edits the scalafmt settings, because that page needs its backend.
 */
@ApiStatus.Internal
class ScalaCodeStyleConfigurableFactory {
  def createConfigurable(baseSettings: CodeStyleSettings, modelSettings: CodeStyleSettings): CodeStyleConfigurable =
    new CodeStyleAbstractConfigurable(baseSettings, modelSettings, ScalaLanguage.INSTANCE.getDisplayName) {
      override protected def createPanel(settings: CodeStyleSettings): CodeStyleAbstractPanel =
        new TabbedLanguageCodeStylePanel(ScalaLanguage.INSTANCE, getCurrentSettings, settings) {}
    }
}

object ScalaCodeStyleConfigurableFactory {
  def getInstance: ScalaCodeStyleConfigurableFactory =
    ApplicationManager.getApplication.getService(classOf[ScalaCodeStyleConfigurableFactory])
}
