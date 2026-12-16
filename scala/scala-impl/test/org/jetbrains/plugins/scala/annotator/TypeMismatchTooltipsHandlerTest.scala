package org.jetbrains.plugins.scala.annotator

import com.intellij.openapi.editor.event.{EditorMouseEvent, EditorMouseEventArea, EditorMouseMotionListener}
import com.intellij.openapi.editor.impl.event.EditorEventMulticasterImpl
import com.intellij.openapi.editor.{Editor, EditorFactory, LogicalPosition}
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TraceableDisposable
import com.intellij.openapi.vfs.VirtualFile
import org.jetbrains.plugins.scala.base.SimpleTestCase
import org.jetbrains.plugins.scala.lang.refactoring.mock.EditorMock

import java.awt.Point
import java.awt.event.MouseEvent
import javax.swing.JComponent
import scala.jdk.CollectionConverters.ListHasAsScala

class TypeMismatchTooltipsHandlerTest extends SimpleTestCase {

  def testMouseMotionHandlingAfterClosingEditor(): Unit = {
    var editorClosed = false

    val editor: Editor = new EditorMock("", 0) {
      override def isDisposed: Boolean = editorClosed

      override def getProject: Project = fixture.getProject

      override val getVirtualFile: VirtualFile = fixture.createFile("Foo.scala", "")

      override def xyToLogicalPosition(p: Point): LogicalPosition = {
        if (isDisposed) new TraceableDisposable(/*debug = */false).throwDisposalError("Editor is already disposed")
        new LogicalPosition(0, 0)
      }
    }

    val editorEvent = {
      val component = new JComponent() {}
      val mouseEvent = new MouseEvent(component, 0, 0, 0, 0, 0, 0, /*popupTrigger = */false)
      new EditorMouseEvent(editor, mouseEvent, EditorMouseEventArea.EDITING_AREA)
    }

    val editorMouseMotionListeners = {
      val editorEventMulticaster = EditorFactory.getInstance.getEventMulticaster.asInstanceOf[EditorEventMulticasterImpl]
      editorEventMulticaster.getListeners.get(classOf[EditorMouseMotionListener]).asInstanceOf[java.util.List[EditorMouseMotionListener]].asScala
    }

    // Move mouse and immediately close the editor
    editorMouseMotionListeners.foreach(_.mouseMoved(editorEvent))
    editorClosed = true
    try {
      Thread.sleep(200) // TypeMismatchTooltipsHandler.Listener timer delay: 20 ms
    } catch {
      case e: RuntimeException/*TraceableDisposable.DisposalException*/ =>
        // Must not handle mouse movements if the editor is closed
        e.printStackTrace()
    }
  }
}
