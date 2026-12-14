package org.jetbrains.plugins.scala.project.settings

import com.intellij.openapi.module.Module
import com.intellij.psi.{PsiElement, PsiFile}
import org.jetbrains.plugins.scala.compiler.data.ScalaCompilerSettingsState
import org.jetbrains.plugins.scala.project.ProjectPsiFileExt

import java.util.concurrent.atomic.AtomicReference

// TODO This class is needed for the "imported" ScalaCompilerConfigurationPanel.
// TODO It's better to replace it with immutable case classes later.
class ScalaCompilerSettingsProfile(name: String) {

  private var myName: String = name
  private val myModuleNames: AtomicReference[List[String]] = new AtomicReference(Nil)
  private var mySettings = ScalaCompilerSettings.fromState(new ScalaCompilerSettingsState)
  // Only profiles installed in a project notify its configuration. The settings UI edits detached copies.
  private[settings] var onChange: () => Unit = ScalaCompilerSettingsProfile.Detached

  def getName: String = myName

  def initFrom(profile: ScalaCompilerSettingsProfile): Unit = {
    copyFrom(profile)
    onChange()
  }

  def copy: ScalaCompilerSettingsProfile = {
    val profile = new ScalaCompilerSettingsProfile(name)
    profile.copyFrom(this)
    profile
  }

  private def copyFrom(profile: ScalaCompilerSettingsProfile): Unit = {
    myName = profile.getName
    mySettings = profile.getSettings
    myModuleNames.set(profile.moduleNames)
  }

  def moduleNames: List[String] = myModuleNames.get()

  def addModuleName(name: String): Unit = {
    myModuleNames.getAndUpdate(list => name :: list)
    onChange()
  }

  def removeModuleName(name: String): Unit = {
    val previous = myModuleNames.getAndUpdate(list => list.filter(_ != name))
    if (previous.contains(name)) onChange()
  }

  def getSettings: ScalaCompilerSettings = mySettings

  def setSettings(settings: ScalaCompilerSettings): Unit = {
    if (mySettings != settings) {
      mySettings = settings
      onChange()
    }
  }

  // BAD! don't rely on toString for user presentation
  override def toString: String = myName
}

object ScalaCompilerSettingsProfile {
  private[settings] val Detached: () => Unit = () => ()

  def forElement(e: PsiElement): Option[ScalaCompilerSettingsProfile] = e.getContainingFile match {
    case null => None
    case file => forFile(file)
  }

  def forFile(file: PsiFile): Option[ScalaCompilerSettingsProfile] =
    ScalaCompilerSettingsProfileProvider.settingsFor(file)
      .orElse(file.module.map(forModule))

  def forModule(module: Module): ScalaCompilerSettingsProfile =
    ScalaCompilerConfiguration.instanceIn(module.getProject).getProfileForModule(module)
}
