package org.jetbrains.plugins.scala.worksheet.settings

import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import org.jetbrains.plugins.scala.worksheet.WorksheetReplMode

/** Reads the REPL mode from the run type in the worksheet settings */
final class WorksheetSettingsReplMode extends WorksheetReplMode {
  override def isRepl(project: Project, file: VirtualFile): Boolean =
    WorksheetFileSettings(project, file).isRepl
}
