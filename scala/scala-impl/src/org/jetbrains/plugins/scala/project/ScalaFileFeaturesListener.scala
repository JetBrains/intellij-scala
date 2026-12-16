package org.jetbrains.plugins.scala.project

import com.intellij.openapi.vfs.VirtualFile
import com.intellij.util.messages.Topic

/**
 * Changes of the [[ScalaFileFeatures]] of files on the backend (project level),
 * like `VirtualFileJavaLanguageLevelListener` for Java.
 *
 * @see [[ScalaFileFeaturesDataProvider]]
 */
trait ScalaFileFeaturesListener {

  /** The features that [[ScalaFeaturePusher]] stores for the file changed */
  def pushedFeaturesChanged(file: VirtualFile): Unit

  /**
   * The Scala compiler settings changed (see [[ScalaFeaturesRefresher]]),
   * which may change the features of any file of a module
   */
  def compilerSettingsChanged(): Unit
}

object ScalaFileFeaturesListener {
  val Topic: Topic[ScalaFileFeaturesListener] =
    new Topic(classOf[ScalaFileFeaturesListener], com.intellij.util.messages.Topic.BroadcastDirection.NONE)
}
