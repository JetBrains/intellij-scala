package org.jetbrains.plugins.scala.project

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.{ApplicationManager, ReadAction}
import com.intellij.openapi.components.Service
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.impl.{FilePropertyPusher, PushedFilePropertiesUpdater}
import com.intellij.openapi.util.{Disposer, Key}
import com.intellij.util.Alarm
import org.jetbrains.annotations.TestOnly
import org.jetbrains.plugins.scala.lang.psi.impl.ScalaPsiCaches
import org.jetbrains.plugins.scala.project.settings.ScalaCompilerConfiguration

import java.util.concurrent.TimeUnit

/**
 * Updates [[ScalaFeaturePusher]] when the Scala compiler settings change.
 *
 * The platform runs the pushers again only when the project roots change, but the features also depend on the
 * compiler settings (e.g. `-Xsource:3`), which an import may change without changing the roots.
 * (Like `JavaLanguageLevelPusher.pushLanguageLevel` when the project language level changes.)
 *
 * Settings change many times in a row (e.g. once per module during an import), and pushing scans the whole project
 * in dumb mode, so the changes are debounced, and the features are pushed only if a module's features differ from
 * the pushed ones. Then it notifies [[ScalaFileFeaturesListener.compilerSettingsChanged]], since the features are pushed
 * only to the source content, but the other files of a module also have its features.
 */
@Service(Array(Service.Level.PROJECT))
final class ScalaFeaturesRefresher(project: Project) extends Disposable {

  private val alarm = new Alarm(Alarm.ThreadToUse.POOLED_THREAD, this)

  def scheduleRefresh(): Unit = {
    alarm.cancelAllRequests()
    alarm.addRequest(() => refresh(), ScalaFeaturesRefresher.DelayMillis)
  }

  private def refresh(): Unit = if (!project.isDisposed) {
    val isPushedFeaturesOutdated = ReadAction
      .nonBlocking[Boolean](() => hasOutdatedPushedFeatures)
      .expireWhen(() => project.isDisposed)
      .executeSynchronously()
    if (isPushedFeaturesOutdated) {
      val pusher = FilePropertyPusher.EP_NAME.findExtensionOrFail(classOf[ScalaFeaturePusher])
      PushedFilePropertiesUpdater.getInstance(project).pushAll(pusher)
    }
    project.getMessageBus.syncPublisher(ScalaFileFeaturesListener.Topic).compilerSettingsChanged()
  }

  /** Every directory in the source content of a module gets the module's features, so it's enough to check the source roots */
  private def hasOutdatedPushedFeatures: Boolean =
    ModuleManager.getInstance(project).getModules.exists { module =>
      !module.isDisposed && {
        val features = module.features.onlyParsingFeatures.serializeToInt
        ModuleRootManager.getInstance(module).getSourceRoots.exists { root =>
          ScalaFeaturePusher.pushedFeatures(root).exists(_ != features)
        }
      }
    }

  override def dispose(): Unit = ()

  @TestOnly
  def waitForRefresh(): Unit =
    alarm.waitForAllExecuted(10, TimeUnit.SECONDS)
}

object ScalaFeaturesRefresher {

  private val DelayMillis = 300

  private val EnabledInTestsKey: Key[java.lang.Boolean] = Key.create("scala.features.refresher.enabled.in.tests")

  /**
   * Disabled in tests by default: a refresh may start dumb mode after a delay, i.e. at a random point of a test.
   * Enabled per project, because the projects of other tests may stay open (light projects).
   */
  @TestOnly
  def enableInTests(project: Project, parentDisposable: Disposable): Unit = {
    project.putUserData(EnabledInTestsKey, java.lang.Boolean.TRUE)
    Disposer.register(parentDisposable, () => project.putUserData(EnabledInTestsKey, null))
  }

  def apply(project: Project): ScalaFeaturesRefresher =
    project.getService(classOf[ScalaFeaturesRefresher])

  final class CompilerSettingsListener(project: Project) extends ScalaCompilerConfiguration.SettingsListener {
    override def settingsChanged(): Unit = {
      // Options like -source:future can change for-comprehension desugaring without triggering a reparse.
      // Invalidate cached types before highlighting restarts, independently of the delayed push.
      Option(project.getServiceIfCreated(classOf[ScalaPsiCaches])).foreach(_.clearOnNonScalaChange())

      if (!ApplicationManager.getApplication.isUnitTestMode || project.getUserData(EnabledInTestsKey) == java.lang.Boolean.TRUE)
        ScalaFeaturesRefresher(project).scheduleRefresh()
    }
  }
}
