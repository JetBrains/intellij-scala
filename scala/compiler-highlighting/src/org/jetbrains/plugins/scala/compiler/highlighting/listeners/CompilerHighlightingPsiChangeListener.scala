package org.jetbrains.plugins.scala.compiler.highlighting.listeners

import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.GeneratedSourcesFilter
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.impl.compiled.ClsFileImpl
import com.intellij.psi.{PsiFile, PsiTreeChangeAdapter, PsiTreeChangeEvent}
import org.jetbrains.annotations.Nullable
import org.jetbrains.plugins.scala.compiler.highlighting.services.{CompilationLogicService, TriggerService}
import org.jetbrains.plugins.scala.compiler.highlighting.services.core.SourceRole
import org.jetbrains.plugins.scala.compiler.highlighting.triggers.FileTrigger

private[highlighting] class CompilerHighlightingPsiChangeListener(project: Project)
  extends PsiTreeChangeAdapter {

  private val logic = CompilationLogicService(project)

  override def childrenChanged(event: PsiTreeChangeEvent): Unit =
    triggerOnFileChange(event.getFile)

  override def childRemoved(event: PsiTreeChangeEvent): Unit =
    if (event.getFile eq null) {
      val child = event.getChild
      child match {
        case null | _: ClsFileImpl => ()
        case _ => triggerOnFileChange(child.getContainingFile)
      }
    }

  private def triggerOnFileChange(@Nullable psiFile: PsiFile): Unit =
    if ((psiFile ne null) && !project.isDisposed) {
      val virtualFile = psiFile.getVirtualFile
      if (virtualFile ne null) {
        recordModification(virtualFile)
        FileTrigger.trigger(project, virtualFile, "psi change")
        triggerSelectedFilesOtherThan(virtualFile)
      }
    }

  private def recordModification(virtualFile: VirtualFile): Unit =
    SourceRole.of(project, virtualFile) match {
      case SourceRole.Compiled => logic.fileModified(virtualFile)
      case SourceRole.BuildInput => logic.buildInputChanged()
      case SourceRole.Untracked => ()
    }

  /**
   * Schedules the files in the selected editors, except `changed`, which may depend on it.
   * Does nothing when `changed` is a generated source.
   */
  private def triggerSelectedFilesOtherThan(changed: VirtualFile): Unit = {
    val others = FileEditorManager.getInstance(project).getSelectedFiles.filter(_ != changed)
    if others.nonEmpty && !isGeneratedSource(project, changed) then
      others.foreach(selected =>
        TriggerService(project).schedule(selected, s"[${selected.getPresentableName}] ${changed.getPresentableName} changed")
      )
  }
  /** Whether `vf` is a generated source of the `project`. */
  private def isGeneratedSource(project: Project, vf: VirtualFile): Boolean =
    GeneratedSourcesFilter.isGeneratedSourceByAnyFilter(vf, project)
}
