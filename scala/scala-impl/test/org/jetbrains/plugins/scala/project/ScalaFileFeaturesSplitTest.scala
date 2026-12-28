package org.jetbrains.plugins.scala.project

import com.intellij.ide.util.projectWizard.ModuleBuilder
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.module.{JavaModuleType, ModuleType}
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.vfs.{VirtualFile, VirtualFileCustomDataConsumer}
import com.intellij.psi.{PsiFileFactory, PsiManager}
import com.intellij.testFramework.{IndexingTestUtil, PlatformTestUtil, PsiTestUtil, ServiceContainerUtil}
import com.intellij.testFramework.fixtures.JavaCodeInsightFixtureTestCase
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.{BuildersKt, CoroutineScopeKt, Dispatchers}
import kotlinx.coroutines.flow.FlowKt
import kotlinx.serialization.json.JsonObject
import org.jetbrains.plugins.scala.{Scala3Language, ScalaVersion}
import org.jetbrains.plugins.scala.base.libraryLoaders.MockScalaSDKLoader
import org.jetbrains.plugins.scala.compiler.data.CompileOrder
import org.jetbrains.plugins.scala.extensions.{PsiFileExt, inWriteAction}
import org.jetbrains.plugins.scala.lang.lexer.ScalaTokenType
import org.jetbrains.plugins.scala.project.ScalaFileFeaturesSync.Data
import org.jetbrains.plugins.scala.project.settings.{ScalaCompilerConfiguration, ScalaCompilerSettings}
import org.junit.Assert.{assertEquals, assertFalse, assertTrue}

import java.util.concurrent.atomic.AtomicReference
import scala.jdk.CollectionConverters._

class ScalaFileFeaturesSplitTest extends JavaCodeInsightFixtureTestCase {
  def testRenameAndMoveWhileCollectingFeatures(): Unit = {
    val source3Root = myFixture.getTempDirFixture.findOrCreateDir("source3")
    val plainRoot = myFixture.getTempDirFixture.findOrCreateDir("plain")
    for (dir <- Seq(source3Root, plainRoot)) {
      val module = PsiTestUtil.addModule(getProject, JavaModuleType.getModuleType.asInstanceOf[ModuleType[? <: ModuleBuilder]], dir.getName, dir)
      ModuleRootModificationUtil.updateModel(module, model => {
        val entry = model.getContentEntries.head
        entry.removeSourceFolder(entry.getSourceFolders.head)
      })
      new MockScalaSDKLoader().init(using module, ScalaVersion.Latest.Scala_2_13)
      val options = if (dir == source3Root) Seq("-Xsource:3") else Seq.empty
      ScalaCompilerConfiguration.instanceIn(getProject).configureSettingsForModule(module, "test", ScalaCompilerSettings.fromOptions(options, CompileOrder.Mixed))
    }
    IndexingTestUtil.waitUntilIndexesAreReady(getProject)

    // These directories belong to modules but are outside their source roots. Neither has pushed lexer features.
    val dir = inWriteAction(source3Root.createChildDirectory(this, "pkg"))
    val file = inWriteAction(dir.createChildData(this, "A.txt"))
    val latest = new AtomicReference[Data]()
    val values = new ScalaFileFeaturesDataProvider().getValues(getProject, file)
    val collection = FlowKt.onEach[JsonObject](values, (value, _) => {
      latest.set(Data.fromJson(value))
      kotlin.Unit.INSTANCE
    })
    val job = FlowKt.launchIn(collection, CoroutineScopeKt.CoroutineScope(Dispatchers.getDefault))
    def awaitSource3(expected: Boolean): Unit = {
      PlatformTestUtil.waitWithEventsDispatching(s"Expected isSource3=$expected after move", () =>
        Option(latest.get()).flatMap(_.features).exists(_.isSource3 == expected), 10)
    }
    try {
      def awaitEmpty(): Unit = PlatformTestUtil.waitWithEventsDispatching("Clear Scala features", () => latest.get() == Data.Empty, 10)
      awaitEmpty()
      inWriteAction(file.rename(this, "A.scala"))
      awaitSource3(true)
      inWriteAction(dir.move(this, plainRoot))
      awaitSource3(false)
      val targetDir = inWriteAction(source3Root.createChildDirectory(this, "other"))
      inWriteAction(file.move(this, targetDir))
      awaitSource3(true)
      inWriteAction(file.rename(this, "A.txt"))
      awaitEmpty()
    } finally {
      job.cancel(null)
      PlatformTestUtil.waitWithEventsDispatching("Stop collecting Scala file features", () => job.isCompleted, 10)
    }
  }

  def testSameFileInTwoProjects(): Unit = {
    useFrontendFeatures()
    val file = myFixture.addFileToProject("shared/A.scala", "class A")
    val virtualFile = file.getVirtualFile
    val otherProject = openOtherProject()
    PsiTestUtil.addModule(otherProject, JavaModuleType.getModuleType.asInstanceOf[ModuleType[? <: ModuleBuilder]], "shared", virtualFile.getParent)
    IndexingTestUtil.waitUntilIndexesAreReady(otherProject)
    val otherFile = PsiManager.getInstance(otherProject).findFile(virtualFile)
    val source3 = ScalaFeatures.`-Xsource:3 in 2.12.15 or 2.13.7`.onlyParsingFeatures
    val scala2 = ScalaFeatures.defaultScala2.onlyParsingFeatures
    val data = Data(Some(source3))
    ScalaFileFeaturesSync.setSyncedData(getProject, virtualFile, data)
    ScalaFileFeaturesSync.setSyncedData(otherProject, virtualFile, Data(Some(scala2)))
    assertEquals(Some(source3), ScalaFileFeatures.instance.features(file))
    assertEquals(Some(scala2), ScalaFileFeatures.instance.features(otherFile))

    ScalaFileFeaturesSync.setSyncedData(otherProject, virtualFile, Data.Empty)
    assertEquals(None, ScalaFileFeatures.instance.features(otherFile))
    assertEquals(Some(source3), ScalaFileFeatures.instance.features(file))
  }

  def testReparseOpenImportWhenSource3Changes(): Unit = {
    useFrontendFeatures()
    val text = "import a.{b as c}"
    val file = myFixture.addFileToProject("A.scala", text).getVirtualFile
    myFixture.openFileInEditor(file)
    def hasAsKeyword: Boolean =
      PsiManager.getInstance(getProject).findFile(file).findElementAt(text.indexOf("as")).getNode.getElementType == ScalaTokenType.AsKeyword

    assertFalse(hasAsKeyword)
    val source3 = ScalaFeatures.`-Xsource:3 in 2.12.15 or 2.13.7`
    receive(file, Data(Some(source3.onlyParsingFeatures)))
    assertTrue(hasAsKeyword)
    receive(file, Data(Some(ScalaFeatures.defaultScala2.onlyParsingFeatures)))
    assertFalse(hasAsKeyword)
  }

  def testEditorUsesSyncedIndentationFeatures(): Unit = {
    useFrontendFeatures()
    val file = PsiFileFactory.getInstance(getProject).createFileFromText("A.scala", Scala3Language.INSTANCE, "class A")
    val virtualFile = file.getViewProvider.getVirtualFile
    val scala3 = ScalaVersion.Latest.Scala_3
    for (flags <- Seq(ScalaFeatures.custom(scala3, hasNoIndentFlag = true), ScalaFeatures.custom(scala3, hasOldSyntaxFlag = true)).map(_.onlyParsingFeatures)) {
      ScalaFileFeaturesSync.setSyncedData(getProject, virtualFile, Data(Some(flags)))
      assertFalse(file.isIndentationBasedSyntaxSupported)
      assertEquals(Some(flags), ScalaFileFeatures.instance.features(file))
    }
    ScalaFeatures.setAttachedScalaFeatures(file, ScalaFeatures.defaultScala3)
    assertTrue(file.isIndentationBasedSyntaxSupported)
  }

  private def useFrontendFeatures(): Unit =
    ServiceContainerUtil.replaceService(ApplicationManager.getApplication, classOf[ScalaFileFeatures], ScalaFileFeatures.SyncedFileFeatures, getTestRootDisposable)

  private def openOtherProject(): Project = {
    val projectDir = myFixture.getTempDirFixture.findOrCreateDir("other")
    PlatformTestUtil.loadAndOpenProject(projectDir.toNioPath, getTestRootDisposable)
  }

  private def receive(file: VirtualFile, data: Data): Unit = {
    val consumer = VirtualFileCustomDataConsumer.Companion.getEP_NAME.getExtensionList.asScala.find(_.getId == ScalaFileFeaturesSync.Id).get
    BuildersKt.runBlocking[kotlin.Unit](EmptyCoroutineContext.INSTANCE, (_, continuation) =>
      consumer.consumeValueAny(getProject, file, data.toJson, continuation))
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
  }
}
