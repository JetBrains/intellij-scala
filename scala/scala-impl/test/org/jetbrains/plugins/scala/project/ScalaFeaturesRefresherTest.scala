package org.jetbrains.plugins.scala.project

import com.intellij.openapi.project.{Project, RootsChangeRescanningInfo}
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.ex.ProjectRootManagerEx
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.{VfsUtil, VirtualFile}
import com.intellij.psi.PsiManager
import com.intellij.testFramework.{IndexingTestUtil, PlatformTestUtil}
import org.jetbrains.plugins.scala.ScalaVersion
import org.jetbrains.plugins.scala.base.libraryLoaders.MockScalaSDKLoader
import org.jetbrains.plugins.scala.base.{ScalaLightCodeInsightFixtureTestCase, SharedTestProjectToken}
import org.jetbrains.plugins.scala.compiler.data.CompileOrder
import org.jetbrains.plugins.scala.extensions.inWriteAction
import org.jetbrains.plugins.scala.project.settings.{ScalaCompilerConfigurable, ScalaCompilerConfiguration, ScalaCompilerSettings}
import org.junit.Assert.{assertEquals, assertFalse, assertNotNull, assertNull, assertTrue}

/** Compiler settings changes update the features that [[ScalaFeaturePusher]] stores */
class ScalaFeaturesRefresherTest extends ScalaLightCodeInsightFixtureTestCase {

  override protected def loadScalaLibrary: Boolean = false

  override protected def sharedProjectToken: SharedTestProjectToken = SharedTestProjectToken.DoNotShare

  override def setUp(): Unit = {
    super.setUp()
    ScalaFeaturesRefresher.enableInTests(getProject, getTestRootDisposable)
  }

  def testCompilerSettingsChange(): Unit = {
    setScalaSdk(ScalaVersion.Latest.Scala_2_13)
    val file = createFileInSourceRoot("A.scala", "class A")
    setCompilerOptions()
    assertFalse(getModule.features.isSource3)
    assertEquals(Some(getModule.features.serializeToInt), ScalaFeaturePusher.pushedFeatures(sourceRoot))

    setCompilerOptions("-Xsource:3")
    assertTrue(getModule.features.isSource3)
    assertEquals("pushed features", Some(getModule.features.serializeToInt), ScalaFeaturePusher.pushedFeatures(sourceRoot))
    val psiFile = PsiManager.getInstance(getProject).findFile(file)
    assertTrue("features of the file", ScalaFeaturePusher.getFeatures(psiFile).exists(_.isSource3))
  }

  def testOnlyInstalledProfilesTriggerRefresh(): Unit = {
    val configuration = ScalaCompilerConfiguration(getProject)
    val installed = configuration.defaultProfile
    val draft = installed.copy
    val settings = ScalaCompilerSettings.fromOptions(Seq("-Xsource:3"), CompileOrder.Mixed)
    val before = configuration.getModificationCount
    val configurable = new ScalaCompilerConfigurable(getProject)
    try {
      configurable.reset()
      assertFalse(configurable.isModified)
    } finally configurable.disposeUIResources()
    draft.setSettings(settings)
    assertEquals(before, configuration.getModificationCount)
    assertNull("refresh after editing a detached profile", refresherIfCreated(getProject))

    configuration.defaultProfile = draft
    assertTrue(configuration.getModificationCount > before)
    assertNotNull("refresh after installing a profile", refresherIfCreated(getProject))
    ScalaFeaturesRefresher(getProject).waitForRefresh()

    // the replaced profile is detached
    val afterInstall = configuration.getModificationCount
    installed.setSettings(settings)
    assertEquals(afterInstall, configuration.getModificationCount)
  }

  def testEditingOtherProjectsProfileLeavesThisProjectIdle(): Unit = {
    val otherProject = PlatformTestUtil.loadAndOpenProject(FileUtil.createTempDirectory("other", null, true).toPath, getTestRootDisposable)
    val otherConfiguration = ScalaCompilerConfiguration(otherProject)
    val configuration = ScalaCompilerConfiguration(getProject)
    val before = configuration.getModificationCount
    val otherBefore = otherConfiguration.getModificationCount

    otherConfiguration.defaultProfile.setSettings(ScalaCompilerSettings.fromOptions(Seq("-Xsource:3"), CompileOrder.Mixed))
    assertTrue(otherConfiguration.getModificationCount > otherBefore)
    assertEquals(before, configuration.getModificationCount)
    assertNull(refresherIfCreated(getProject))
  }

  private def refresherIfCreated(project: Project): ScalaFeaturesRefresher =
    project.getServiceIfCreated(classOf[ScalaFeaturesRefresher])

  private def setCompilerOptions(options: String*): Unit = {
    val settings = ScalaCompilerSettings.fromOptions(options, CompileOrder.Mixed)
    ScalaCompilerConfiguration.instanceIn(getProject).configureSettingsForModule(getModule, "test", settings)
    ScalaFeaturesRefresher(getProject).waitForRefresh()
    IndexingTestUtil.waitUntilIndexesAreReady(getProject)
  }

  private def setScalaSdk(version: ScalaVersion): Unit = {
    inWriteAction {
      ProjectRootManagerEx.getInstanceEx(getProject).makeRootsChange(
        () => new MockScalaSDKLoader().init(using getModule, version),
        RootsChangeRescanningInfo.TOTAL_RESCAN
      )
    }
    IndexingTestUtil.waitUntilIndexesAreReady(getProject)
  }

  private def createFileInSourceRoot(name: String, text: String): VirtualFile = inWriteAction {
    val file = sourceRoot.createChildData(this, name)
    VfsUtil.saveText(file, text)
    file
  }

  private def sourceRoot: VirtualFile =
    ModuleRootManager.getInstance(getModule).getSourceRoots.head
}
