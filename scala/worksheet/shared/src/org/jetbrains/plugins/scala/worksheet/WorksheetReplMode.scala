package org.jetbrains.plugins.scala.worksheet

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import org.jetbrains.annotations.ApiStatus

/**
 * Whether a worksheet runs in the REPL mode, see [[WorksheetFile.isRepl]].
 *
 * The run type is a backend setting of the worksheet, so the language layer only knows this interface. Without an
 * implementation (e.g. on a frontend) a worksheet is in the default REPL mode. The mode doesn't affect lexing or
 * parsing.
 */
@ApiStatus.Internal
trait WorksheetReplMode {
  def isRepl(project: Project, file: VirtualFile): Boolean
}

object WorksheetReplMode {
  def instance: WorksheetReplMode =
    ApplicationManager.getApplication.getService(classOf[WorksheetReplMode]) match {
      case null    => DefaultReplMode
      case service => service
    }

  /** Matches the default run type of the backend, `WorksheetExternalRunType.getDefaultRunType` */
  private object DefaultReplMode extends WorksheetReplMode {
    override def isRepl(project: Project, file: VirtualFile): Boolean = true
  }
}
