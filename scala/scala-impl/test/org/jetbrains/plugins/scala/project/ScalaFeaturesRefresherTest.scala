package org.jetbrains.plugins.scala.project

import com.intellij.openapi.project.{Project, RootsChangeRescanningInfo}
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.ex.ProjectRootManagerEx
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.{VfsUtil, VirtualFile}
import com.intellij.psi.PsiManager
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.{IndexingTestUtil, PlatformTestUtil}
import org.jetbrains.plugins.scala.ScalaVersion
import org.jetbrains.plugins.scala.base.libraryLoaders.MockScalaSDKLoader
import org.jetbrains.plugins.scala.base.{ScalaLightCodeInsightFixtureTestCase, SharedTestProjectToken}
import org.jetbrains.plugins.scala.compiler.data.CompileOrder
import org.jetbrains.plugins.scala.extensions.inWriteAction
import org.jetbrains.plugins.scala.lang.psi.api.expr.ScFor
import org.jetbrains.plugins.scala.project.settings.{ScalaCompilerConfigurable, ScalaCompilerConfiguration, ScalaCompilerSettings}
import org.junit.Assert.{assertEquals, assertFalse, assertNotNull, assertNull, assertTrue}

import java.util.concurrent.ConcurrentLinkedQueue
import scala.jdk.CollectionConverters._

/** Compiler settings changes update the features that [[ScalaFeaturePusher]] stores, and notify [[ScalaFileFeaturesListener]] */
class ScalaFeaturesRefresherTest extends ScalaLightCodeInsightFixtureTestCase {

  override protected def loadScalaLibrary: Boolean = false

  override protected def sharedProjectToken: SharedTestProjectToken = SharedTestProjectToken.DoNotShare

  private val events = new ConcurrentLinkedQueue[String]()

  override def setUp(): Unit = {
    super.setUp()
    ScalaFeaturesRefresher.enableInTests(getProject, getTestRootDisposable)

    getProject.getMessageBus.connect(getTestRootDisposable).subscribe(ScalaFileFeaturesListener.Topic, new ScalaFileFeaturesListener {
      override def pushedFeaturesChanged(file: VirtualFile): Unit = events.add(s"pushedFeaturesChanged(${file.getName})")
      override def compilerSettingsChanged(): Unit = events.add("compilerSettingsChanged")
    })
  }

  def testCompilerSettingsChange(): Unit = {
    setScalaSdk(ScalaVersion.Latest.Scala_2_13)
    val file = createFileInSourceRoot("A.scala", "class A")
    setCompilerOptions()
    assertFalse(getModule.features.isSource3)
    assertEquals(Some(getModule.features.onlyParsingFeatures.serializeToInt), ScalaFeaturePusher.pushedFeatures(sourceRoot))

    events.clear()
    setCompilerOptions("-Xsource:3")
    assertTrue(getModule.features.isSource3)
    assertEquals("pushed features", Some(getModule.features.onlyParsingFeatures.serializeToInt), ScalaFeaturePusher.pushedFeatures(sourceRoot))
    val psiFile = PsiManager.getInstance(getProject).findFile(file)
    assertTrue("features of the file", ScalaFeaturePusher.getFeatures(psiFile).exists(_.isSource3))
    assertTrue(s"events: $events", events.contains("compilerSettingsChanged"))
    assertTrue(s"events: $events", events.contains("pushedFeaturesChanged(A.scala)"))

    // the pushed features are up to date, so nothing is pushed
    events.clear()
    setCompilerOptions("-Xsource:3")
    assertEquals(Seq("compilerSettingsChanged"), events.asScala.toSeq.distinct)
  }

  def testSourceFutureChangesForDesugaringWithoutReparsing(): Unit = {
    setScalaSdk(ScalaVersion.Latest.Scala_3_3)
    val file = createFileInSourceRoot("A.scala", "object A { val y = for ((a, b) <- xs) yield a }")
    val psiFile = PsiManager.getInstance(getProject).findFile(file)
    val loop = PsiTreeUtil.findChildOfType(psiFile, classOf[ScFor])
    def usesWithFilter: Boolean = loop.desugared().get.getText.contains("withFilter")

    assertTrue(usesWithFilter)
    events.clear()
    setCompilerOptions("-source:future")
    assertTrue(loop.isValid)
    assertFalse(usesWithFilter)

    setCompilerOptions()
    assertTrue(loop.isValid)
    assertTrue(usesWithFilter)
    assertEquals(Seq("compilerSettingsChanged"), events.asScala.toSeq.distinct)
  }

  def testOnlyConfigurationOperationsTriggerRefresh(): Unit = {
    val configuration = ScalaCompilerConfiguration(getProject)
    val draft = configuration.defaultProfile.copy
    val configurable = new ScalaCompilerConfigurable(getProject)
    try {
      configurable.reset()
      assertFalse(configurable.isModified)
    } finally configurable.disposeUIResources()
    draft.setSettings(ScalaCompilerSettings.fromOptions(Seq("-Xsource:3"), CompileOrder.Mixed))
    assertNull("refresh after editing a copy of a profile", refresherIfCreated(getProject))

    configuration.defaultProfile = draft
    assertNotNull("refresh after installing a profile", refresherIfCreated(getProject))
    ScalaFeaturesRefresher(getProject).waitForRefresh()
    assertTrue(s"events: $events", events.contains("compilerSettingsChanged"))
  }

  def testChangingOtherProjectsSettingsLeavesThisProjectIdle(): Unit = {
    val otherProject = PlatformTestUtil.loadAndOpenProject(FileUtil.createTempDirectory("other", null, true).toPath, getTestRootDisposable)
    val otherConfiguration = ScalaCompilerConfiguration(otherProject)
    val profile = otherConfiguration.defaultProfile.copy
    profile.setSettings(ScalaCompilerSettings.fromOptions(Seq("-Xsource:3"), CompileOrder.Mixed))

    otherConfiguration.defaultProfile = profile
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
