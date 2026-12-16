package org.jetbrains.plugins.scala.frontend.features

import com.intellij.ide.highlighter.HighlighterFactory
import com.intellij.openapi.application.{ApplicationManager, ModalityState, ReadAction}
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.highlighter.EditorHighlighter
import com.intellij.openapi.fileEditor.{FileEditor, FileEditorManager, FileOpenedSyncListener, TextEditor}
import com.intellij.openapi.fileEditor.ex.FileEditorWithProvider
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.{VirtualFile, VirtualFileCustomDataConsumer}
import com.intellij.util.FileContentUtilCore
import com.intellij.util.concurrency.NonUrgentExecutor
import kotlin.coroutines.Continuation
import kotlin.reflect.KType
import kotlinx.serialization.json.JsonObject
import org.jetbrains.plugins.scala.project.ScalaFileFeaturesSync

/**
 * Receives the [[org.jetbrains.plugins.scala.project.ScalaFileFeatures]] of a file from the backend
 * (`ScalaFileFeaturesDataProvider`) and, when they change, reparses and rehighlights the file with them.
 *
 * @see [[ScalaFileFeaturesSync]]
 */
final class ScalaFileFeaturesDataConsumer extends VirtualFileCustomDataConsumer[JsonObject] {

  import ScalaFileFeaturesDataConsumer._

  override def getId: String = ScalaFileFeaturesSync.Id

  override def getDataType: KType = ScalaFileFeaturesSync.DataType

  override def consumeValue(
    project: Project,
    virtualFile: VirtualFile,
    value: JsonObject,
    continuation: Continuation[? >: kotlin.Unit],
  ): AnyRef = {
    val data = ScalaFileFeaturesSync.Data.fromJson(value)
    if (Log.isTraceEnabled) Log.trace(s"Scala features of ${virtualFile.getName}: $value -> $data")

    if (ScalaFileFeaturesSync.setSyncedData(project, virtualFile, data)) {
      ApplicationManager.getApplication.invokeLater(
        () => if (virtualFile.isValid) {
          FileContentUtilCore.reparseFiles(virtualFile)
          val manager = FileEditorManager.getInstance(project)
          manager.getAllEditorList(virtualFile).forEach(resetHighlighter(manager, virtualFile, _))
        },
        ModalityState.nonModal(),
        project.getDisposed,
      )
    }

    kotlin.Unit.INSTANCE
  }
}

private object ScalaFileFeaturesDataConsumer {

  private val Log = Logger.getInstance(classOf[ScalaFileFeaturesDataConsumer])

  /** An editor can prepare its lexer before the payload arrives and join the manager after the update. */
  final class EditorOpened extends FileOpenedSyncListener {
    override def fileOpenedSync(manager: FileEditorManager, file: VirtualFile, editors: java.util.List[FileEditorWithProvider]): Unit =
      if (ScalaFileFeaturesSync.syncedData(manager.getProject, file).isDefined)
        editors.forEach(entry => resetHighlighter(manager, file, entry.getFileEditor))
  }

  private def resetHighlighter(manager: FileEditorManager, file: VirtualFile, fileEditor: FileEditor): Unit =
    fileEditor match {
      case textEditor: TextEditor => textEditor.getEditor match {
        case editor: EditorEx if !editor.isDisposed =>
          manager.runWhenLoaded(editor, () =>
            ReadAction
              .nonBlocking[EditorHighlighter](() => {
                val highlighter = HighlighterFactory.createHighlighter(manager.getProject, file)
                highlighter.setText(editor.getDocument.getImmutableCharSequence)
                highlighter
              })
              .expireWith(textEditor)
              .expireWhen(() => !file.isValid || editor.isDisposed)
              .coalesceBy(ScalaFileFeaturesDataConsumer, editor)
              .finishOnUiThread(ModalityState.any(), editor.setHighlighter)
              .submit(NonUrgentExecutor.getInstance)
          )
        case _ =>
      }
      case _ =>
    }
}
