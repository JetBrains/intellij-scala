package org.jetbrains.plugins.scala.compiler.highlighting.services

import com.intellij.codeInsight.daemon.impl.{HighlightInfo, HighlightInfoType}
import com.intellij.openapi.application.{ApplicationManager, ModalityState, ReadAction}
import com.intellij.openapi.components.Service
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.editor.{Document, Editor, EditorFactory}
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.{PsiDocumentManager, PsiElement, PsiFile, PsiManager}
import com.intellij.util.concurrency.annotations.{RequiresBackgroundThread, RequiresEdt, RequiresReadLock}
import org.jetbrains.jps.incremental.scala.Client.PosInfo
import org.jetbrains.plugins.scala.compiler.highlighting.core.CompilerGeneratedStateManager
import org.jetbrains.plugins.scala.compiler.highlighting.events.HighlightingPhaseEvents.CompilationDurationEvent.HighlightingPhaseID
import org.jetbrains.plugins.scala.compiler.highlighting.events.HighlightingPhaseEvents.{CompilationDurationEvent, HighlightingEvent}
import org.jetbrains.plugins.scala.compiler.highlighting.listeners.ExternalHighlightingAppliedListener
import org.jetbrains.plugins.scala.compiler.highlighting.services.core.{ExternalHighlightingFixProvider, ExternalHighlightingUpdater, HighlightInfoFactory, HighlightingRangeCalculator}
import org.jetbrains.plugins.scala.compiler.highlighting.util.TracingUtil.endTrace
import org.jetbrains.plugins.scala.compiler.tracing.Tracing
import org.jetbrains.plugins.scala.compiler.tracing.core.events.BaseEvent
import org.jetbrains.plugins.scala.editor.DocumentExt
import org.jetbrains.plugins.scala.extensions.{ObjectExt, PsiElementExt}
import org.jetbrains.plugins.scala.lang.psi.api.base.ScStableCodeReference
import org.jetbrains.plugins.scala.lang.psi.api.expr.ScExpression
import org.jetbrains.plugins.scala.lang.psi.impl.CompilerType
import org.jetbrains.plugins.scala.settings.ScalaHighlightingMode
import org.jetbrains.plugins.scala.util.{CanonicalPath, CompilationId}

import java.util.concurrent.Callable
import java.util.concurrent.atomic.AtomicBoolean
import scala.collection.immutable
import scala.util.control.NonFatal

/**
 * Orchestrates the application of external compiler diagnostics to the workspace.
 *
 * This service manages the asynchronous lifecycle, thread boundaries, and state mapping
 * required to retrieve raw compiler data, transform it into IDE-compatible structures,
 * and render those structures onto the active interface safely.
 */
@Service(Array(Service.Level.PROJECT))
private[highlighting] final class ExternalHighlightersService(project: Project) {
  self =>

  import ExternalHighlightersService.{AppliedHighlightings, HighlightInfoData, HighlightingData}

  private val errorTypes: Set[HighlightInfoType] = Set(HighlightInfoType.ERROR, HighlightInfoType.WRONG_REF)

  private val rangeCalculator = new HighlightingRangeCalculator()
  private val fixProvider = new ExternalHighlightingFixProvider(project)
  private val highlightInfoFactory = new HighlightInfoFactory(project, rangeCalculator, fixProvider)
  private val updater = new ExternalHighlightingUpdater(project, self)
  private val tracer = Tracing(project)

  private def notifyHighlightingApplied(virtualFiles: Set[VirtualFile]): Unit =
    BackgroundExecutorService.executeOnBackgroundThreadInNotDisposed(project) {
      project.getMessageBus
        .syncPublisher(ExternalHighlightingAppliedListener.topic)
        .highlightingApplied(virtualFiles)
    }

  /**
   * Applies the recorded diagnostics for `virtualFiles` to the editors showing them. The state is read when the work
   * runs, not when it is scheduled.
   *
   * A file is applied only if its recorded results were computed from its current text, checked when the
   * highlightings are built and again on the EDT. Otherwise, it is left as is: the editor keeps moving its
   * highlighters with the text until its own compilation replaces them.
   */
  def applyHighlightingState(virtualFiles: Set[VirtualFile], compilationId: CompilationId): Unit = {
    if (project.isDisposed) return
    val passId = HighlightingEvent.id()
    val span = tracer.begin(HighlightingEvent(compilationId, passId))

    val readActionCallable: Callable[HighlightInfoData] = { () =>
      val state = CompilerGeneratedStateManager.get(project).toHighlightingState
      val filteredVirtualFiles = filterFilesToHighlightBasedOnFileLevel(virtualFiles)
      val psiManager = PsiManager.getInstance(project)
      val shown = for {
        editor <- EditorFactory.getInstance().getAllEditors.toSeq if !project.isDisposed
        editorProject <- Option(editor.getProject) if editorProject == project
        document = editor.getDocument
        virtualFile <- document.virtualFile if filteredVirtualFiles.contains(virtualFile)
        psiFile <- Option(psiManager.findFile(virtualFile)) if ScalaHighlightingMode.isShowErrorsFromCompilerEnabled(psiFile)
      } yield (editor, document, virtualFile, psiFile)
      val (current, stale) = shown.partition { case (_, _, virtualFile, _) => state.describesCurrentText(virtualFile) }
      val data = current.map { case (editor, document, virtualFile, psiFile) =>
        val externalHighlights = state.externalHighlightings(virtualFile)
        val highlightInfos = highlightInfoFactory.calculateHighlightInfos(externalHighlights, document, psiFile, passId)
        HighlightingData(editor, document, psiFile, virtualFile, highlightInfos, document.getModificationStamp)
      }

      var elements = Vector.empty[PsiElement]
      // Types only for the focused editor (could be extended to all open ones), and only on the compiled text: a
      // type goes to the expression with exactly the recorded range, which on other text is a different one.
      Option(FileEditorManager.getInstance(project).getFocusedEditor)
        .filter(editor => state.describesCurrentText(editor.getFile))
        .foreach { editor =>
          state.externalTypes(editor.getFile).foreach { case ((begin, end), tpe) =>
            val psiFile = PsiManager.getInstance(project).findFile(editor.getFile)
            val document = PsiDocumentManager.getInstance(project).getDocument(psiFile)

            def toOffset(pos: PosInfo): Int = document.getLineStartOffset(pos.line - 1) + pos.column - 1

            val range = new TextRange(toOffset(begin), toOffset(end))
            psiFile
              .depthFirst(_.getTextRange.contains(range)) // Optimized iteration
              .filter(_.getTextRange == range)
              .find(e => e.is[ScExpression, ScStableCodeReference])
              .foreach { e =>
                // Skip if the same value already exists
                if (!CompilerType(e).contains(tpe)) {
                  // Doesn't require a write action
                  CompilerType(e) = Some(tpe)
                  elements :+= e
                }
              }
          }
        }
      HighlightInfoData(data, elements, stale.map { case (_, _, virtualFile, _) => virtualFile }.toSet)
    }

    /**
     * Closes `span` with the applied and stale files, at most once: an ended span silently drops a second `end`
     * and its attributes. The promise callback runs before the `finishOnUiThread` action, so a "did the UI action
     * run?" flag would still be false there and close the span early, with no files.
     */
    val endAction: AppliedHighlightings => Unit = {
      val ended = new AtomicBoolean(false)

      result =>
        if (ended.compareAndSet(false, true)) {
          tracer.mapAndEnd(span) {
            case event: HighlightingEvent =>
              Some(event.copy(files = result.applied.map(_.toString), stale = result.stale.map(_.toString)).closed())
            case e => Some(e.closed())
          }
          if (isUnitTestMode) {
            notifyHighlightingApplied(result.applied)
          }
        }
    }

    val promise = ReadAction
      .nonBlocking(readActionCallable)
      .inSmartMode(project)
      .expireWhen(() => project.isDisposed)
      .coalesceBy(compilationId)
      .finishOnUiThread(ModalityState.nonModal(), { data =>
        val result =
          try updater.applyHighlightingInfo(data)
          catch {
            case NonFatal(t) =>
              // Nothing reached the editors, but the span still has to be closed.
              endAction(AppliedHighlightings.empty)
              throw t
          }
        // Stale in the read action, plus those the updater found edited since.
        endAction(result.copy(stale = result.stale ++ data.staleFiles))
      })
      .submit(BackgroundExecutorService.instance(project).executor)

    // A canceled or failed submission never reaches the UI action, so its span is closed here.
    promise.onProcessed { _ =>
      if (!promise.isSucceeded) {
        endAction(AppliedHighlightings.empty)
      }
    }
  }

  /**
   * Applies the diagnostics already recorded for `files` to whichever editors are showing them, compiling
   * nothing.
   *
   * Recorded diagnostics only reach an editor as a compilation finishes, so a file that had no editor open
   * at that moment carries results that were never displayed.
   *
   * A file whose recorded results were computed from a text other than the one it has now is left as it is, as
   * [[applyHighlightingState]] does for every file, and files that have become invalid meanwhile are dropped.
   *
   * A file with no recorded results renders as clean, which is also what the compiler records explicitly for
   * a file it found no problems in.
   *
   * @return how many recorded diagnostics the files had between them
   */
  def renderRecordedDiagnostics(files: Set[VirtualFile], requestId: Any): Int =
    if (files.isEmpty) 0
    else {
      val recorded = CompilerGeneratedStateManager.get(project).toHighlightingState
      val mockCompilationId = ExternalHighlightersService.renderOf()
      tracer.instant(BaseEvent("Getting recorded highlightings", parentKey = Some(requestId), 
        key = Some(HighlightingPhaseID(mockCompilationId)), closeParent = true, closeOnEnd = false))
      applyHighlightingState(files, mockCompilationId)
      tracer.endTrace(CompilationDurationEvent.key(mockCompilationId), "Highlighting dispatched")
      files.toSeq.map(recorded.externalHighlightings(_).size).sum
    }

  /**
   * Reports to the Wolf the files the recorded diagnostics have errors in, and clears the rest.
   *
   * Runs on the calling thread so that successive compilations reach the Wolf in order.
   */
  @RequiresBackgroundThread
  def updateWolf(): Unit = {
    val update: Callable[Unit] = { () =>
      val state = CompilerGeneratedStateManager.get(project).toHighlightingState
      updater.informWolf(filterFilesToHighlightBasedOnFileLevel(state.filesWithHighlightings(errorTypes)))
    }
    ReadAction
      .nonBlocking(update)
      .expireWhen(() => project.isDisposed)
      .executeSynchronously()
  }

  def eraseAllHighlightings(): Unit = {
    updater.eraseAllHighlightings()
  }

  /** Removes the compiler highlighters from the editor. Must be called on the EDT. */
  @RequiresEdt
  def eraseEditorHighlightings(editor: Editor): Unit =
    updater.eraseEditorHighlightings(editor)

  /** Clears the problems the compiler reported for the file to the Wolf. Must not be called on the EDT. */
  @RequiresBackgroundThread
  def clearWolfProblems(file: VirtualFile): Unit =
    updater.clearWolfProblems(file, this)

  @RequiresReadLock
  private def filterFilesToHighlightBasedOnFileLevel(files: Set[VirtualFile]): Set[VirtualFile] = {
    val manager = PsiManager.getInstance(project)
    files.filter { vf =>
      ProgressManager.checkCanceled()
      if (vf.isValid) {
        val psiFile = manager.findFile(vf)
        if (psiFile ne null) ScalaHighlightingMode.shouldHighlightBasedOnFileLevel(psiFile, project) else false
      } else false
    }
  }

  private def isUnitTestMode = {
    ApplicationManager.getApplication.isUnitTestMode
  }
}

private[highlighting] object ExternalHighlightersService {
  final val ScalaCompilerPassId = 979132998

  /**
   * Identifies one application of already-recorded diagnostics. Whether each file can take them is checked per file
   * when they are applied, so this carries no document versions. The timestamp is unique, which keeps the work from
   * coalescing with any other.
   */
  private def renderOf(): CompilationId =
    CompilationId(System.nanoTime(), immutable.HashMap.empty[CanonicalPath, Long])

  /** @param staleFiles the files left out because their recorded results describe another text */
  final case class HighlightInfoData(highlightingData: Seq[HighlightingData],
                                     psiElements: Seq[PsiElement],
                                     staleFiles: Set[VirtualFile])

  /**
   * What one application did: the files whose editors received their highlightings, and the files left as they
   * were because their results no longer describe their text.
   */
  final case class AppliedHighlightings(applied: Set[VirtualFile], stale: Set[VirtualFile])

  object AppliedHighlightings {
    val empty: AppliedHighlightings = AppliedHighlightings(Set.empty, Set.empty)
  }

  /** @param textStamp the document's modification stamp `highlightInfos` were built against */
  final case class HighlightingData(editor: Editor,
                                    document: Document,
                                    psiFile: PsiFile,
                                    virtualFile: VirtualFile,
                                    highlightInfos: Set[HighlightInfo],
                                    textStamp: Long)

  final val Log: Logger = Logger.getInstance(classOf[ExternalHighlightersService])

  def apply(project: Project): ExternalHighlightersService =
    project.getService(classOf[ExternalHighlightersService])

  final case class TextRangeWithEndOfLine(textRange: TextRange, endOfLine: Boolean)
}
