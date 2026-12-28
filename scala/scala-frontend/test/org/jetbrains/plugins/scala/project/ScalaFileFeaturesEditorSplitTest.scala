package org.jetbrains.plugins.scala.project

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.fileEditor.{FileDocumentManager, FileEditorManager, FileEditorManagerListener, TextEditor}
import com.intellij.openapi.fileEditor.impl.text.AsyncEditorLoader
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.StringEscapesTokenTypes
import com.intellij.testFramework.{FileEditorManagerTestCase, PlatformTestUtil, ServiceContainerUtil}
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.BuildersKt
import org.jetbrains.plugins.scala.ScalaVersion
import org.jetbrains.plugins.scala.frontend.features.ScalaFileFeaturesDataConsumer
import org.jetbrains.plugins.scala.lang.lexer.ScalaTokenTypes
import org.jetbrains.plugins.scala.project.ScalaFileFeaturesSync.Data
import org.junit.Assert.{assertEquals, assertNotNull, assertTrue}

import javax.swing.JSplitPane
import scala.jdk.CollectionConverters._

class ScalaFileFeaturesEditorSplitTest extends FileEditorManagerTestCase {
  private val text = "object A { val s = raw\"\\u0023\" }"
  private val flags = ScalaFeatures.custom(
    ScalaVersion.Latest.Scala_2_13,
    source3Options = Source3Options.none.copy(isSource3Enabled = true, unicodeEscapesRaw = true),
  ).onlyParsingFeatures
  private val data = Data(Some(flags))

  override def setUp(): Unit = {
    super.setUp()
    ServiceContainerUtil.replaceService(ApplicationManager.getApplication, classOf[ScalaFileFeatures], ScalaFileFeatures.SyncedFileFeatures, getTestRootDisposable)
  }

  def testRawStringLexerWhenFeaturesArriveDuringOpen(): Unit = {
    val file = myFixture.addFileToProject("A.scala", text).getVirtualFile
    val document = FileDocumentManager.getInstance.getDocument(file)
    val offset = text.indexOf('\\')
    var received = false
    getProject.getMessageBus.connect(getTestRootDisposable).subscribe(FileEditorManagerListener.Before.FILE_EDITOR_MANAGER, new FileEditorManagerListener.Before {
      override def beforeFileOpened(source: FileEditorManager, opening: VirtualFile): Unit = if (opening == file) {
        // The editor has prepared its highlighter but the consumer cannot find it in the manager yet.
        assertTrue(source.getAllEditorList(file).isEmpty)
        val prepared = EditorFactory.getInstance.getEditors(document, getProject).collect { case e: EditorEx => e }
        assertEquals(List(StringEscapesTokenTypes.VALID_STRING_ESCAPE_TOKEN), prepared.map(_.getHighlighter.createIterator(offset).getTokenType).toList)
        received = ScalaFileFeaturesSync.setSyncedData(getProject, file, data)
      }
    })
    myFixture.openFileInEditor(file)
    assertTrue("Expected a payload before the editor was published", received)
    PlatformTestUtil.waitWithEventsDispatching("Highlight with the features received during open", () =>
      manager.getAllEditorList(file).asScala.collectFirst { case t: TextEditor => t.getEditor.asInstanceOf[EditorEx] }
        .exists(_.getHighlighter.createIterator(offset).getTokenType == ScalaTokenTypes.tINTERPOLATED_STRING), 10)
  }

  def testRawStringLexerUpdatesInBothSplits(): Unit = {
    val file = myFixture.addFileToProject("A.scala", text).getVirtualFile
    myFixture.openFileInEditor(file)
    assertNotNull(manager.getCurrentWindow.split(JSplitPane.HORIZONTAL_SPLIT, true, file, false))
    def openEditors = manager.getAllEditorList(file).asScala.collect { case t: TextEditor => t.getEditor.asInstanceOf[EditorEx] }.toList
    PlatformTestUtil.waitWithEventsDispatching("Load both editors", () => {
      val editors = openEditors
      editors.size == 2 && editors.forall(AsyncEditorLoader.isEditorLoaded)
    }, 10)
    val editors = openEditors
    val offset = text.indexOf('\\')
    def tokens = editors.map(_.getHighlighter.createIterator(offset).getTokenType)
    assertEquals(List.fill(2)(StringEscapesTokenTypes.VALID_STRING_ESCAPE_TOKEN), tokens)

    BuildersKt.runBlocking[kotlin.Unit](EmptyCoroutineContext.INSTANCE, (_, continuation) =>
      new ScalaFileFeaturesDataConsumer().consumeValue(getProject, file, data.toJson, continuation))
    PlatformTestUtil.waitWithEventsDispatching("Update raw string highlighting in both editors", () =>
      tokens == List.fill(2)(ScalaTokenTypes.tINTERPOLATED_STRING), 10)
  }
}
