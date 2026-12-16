package org.jetbrains.plugins.scala.annotator

import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
import com.intellij.codeInsight.daemon.impl.{DaemonCodeAnalyzerImpl, HighlightInfo}
import com.intellij.openapi.application.{ModalityState, ReadAction}
import com.intellij.openapi.editor.event.{EditorMouseEvent, EditorMouseMotionListener}
import com.intellij.openapi.editor.impl.EditorMouseHoverPopupControl
import com.intellij.openapi.editor.{Editor, EditorFactory}
import com.intellij.openapi.project.DumbService.isDumb
import com.intellij.openapi.project.Project
import com.intellij.util.concurrency.AppExecutorUtil
import org.jetbrains.plugins.scala.annotator.TypeMismatchError.TypeMismatchErrorProblemGroup
import org.jetbrains.plugins.scala.project.ProjectExt
import org.jetbrains.plugins.scala.settings.ScalaProjectSettings
import org.jetbrains.plugins.scala.startup.ProjectActivity

import javax.swing.Timer

// Annotation.setTooltip is shown both on mouse hover (EditorMouseHoverPopupManager), and on Ctrl / Cmd + F1 (ShowErrorDescriptionAction)
// But when type mismatch hints are enabled, we don't want tooltips on mouse hover (on the expression), but still want tooltips on the explicit action.
// https://youtrack.jetbrains.com/issue/SCL-15782
private final class TypeMismatchTooltipsHandler extends ProjectActivity {
  override def execute(project: Project): Unit = {
    val listener = new TypeMismatchTooltipsHandler.Listener(project)
    EditorFactory.getInstance().getEventMulticaster.addEditorMouseMotionListener(listener, project.unloadAwareDisposable)
  }
}

private object TypeMismatchTooltipsHandler {
  private class Listener(project: Project) extends EditorMouseMotionListener {
    // See com.intellij.openapi.editor.impl.EditorMouseHoverPopupControl
    private var popupsWereDisabled = false

    private var mouseMotionEvent: EditorMouseEvent = scala.compiletime.uninitialized

    private val mouseMotionTimer = {
      val timer = new Timer(/*delay = */20/* ms*/, _ => {
        handleMouseMoved(mouseMotionEvent)
        mouseMotionEvent = null
      })
      timer.setRepeats(false)
      timer
    }

    override def mouseMoved(e: EditorMouseEvent): Unit = {
      if (!e.isConsumed && handlingRequired(e)) {
        mouseMotionEvent = e
        mouseMotionTimer.restart()
      }
    }

    private def handlingRequired(e: EditorMouseEvent) = {
      val project = e.getEditor.getProject

      val isFromValidProject = project != null && project.isInitialized && !project.isDisposed

      def isScalaFile = {
        // Optimization: test extension rather than file type, which might depend on extra providers and file contents (see VirtualFile.getFileType)
        val file = e.getEditor.getVirtualFile
        file != null && (file.getExtension == "scala" || file.getExtension == "sc" || file.getExtension == "sbt" || file.getExtension == "mill")
      }

      def typeMismatchHintsEnabled = ScalaProjectSettings.getInstance(project).isTypeMismatchHints

      // There are normally no type mismatch hints until indexing is complete
      isFromValidProject && !isDumb(project) && isScalaFile && typeMismatchHintsEnabled
    }

    private def handleMouseMoved(e: EditorMouseEvent): Unit = {
      // Re-check properties that can differ after the debouncing
      if (!e.isConsumed && project.isInitialized && !project.isDisposed && !e.getEditor.isDisposed) {
        val editor = e.getEditor

        if (ScalaProjectSettings.getInstance(project).isTypeMismatchHints) {
          val point = e.getMouseEvent.getPoint

          val position = editor.xyToLogicalPosition(point)
          val offset = editor.logicalPositionToOffset(position)

          val highlightInfoReadAction = ReadAction.nonBlocking { () =>
            Option(DaemonCodeAnalyzer.getInstance(project).asInstanceOf[DaemonCodeAnalyzerImpl]
              .findHighlightByOffset(editor.getDocument, offset, false))
          }
          highlightInfoReadAction
            .coalesceBy(highlightInfoReadAction.getClass, editor)
            .expireWhen(() => project.isDisposed || editor.isDisposed)
            .finishOnUiThread(ModalityState.nonModal, disableTooltipOnMouseHoverForTypeMismatchErrors(editor, _))
            .submit(AppExecutorUtil.getAppExecutorService)
        } else {
          if (popupsWereDisabled) {
            EditorMouseHoverPopupControl.enablePopups(editor);
            popupsWereDisabled = false
          }
        }
      }
    }

    private def disableTooltipOnMouseHoverForTypeMismatchErrors(editor: Editor, maybeInfo: Option[HighlightInfo]): Unit = {
      val isTypeMismatchError = maybeInfo.exists(_.getProblemGroup == TypeMismatchErrorProblemGroup)

      if (isTypeMismatchError) {
        if (!popupsWereDisabled && !EditorMouseHoverPopupControl.arePopupsDisabled(editor)) {
          EditorMouseHoverPopupControl.disablePopups(editor);
          popupsWereDisabled = true
        }
      } else {
        if (popupsWereDisabled) {
          EditorMouseHoverPopupControl.enablePopups(editor);
          popupsWereDisabled = false
        }
      }
    }

  }
}
