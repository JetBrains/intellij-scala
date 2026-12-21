package org.jetbrains.plugins.scala.projectView

import com.intellij.ide.projectView.impl.nodes.ClassTreeNode
import com.intellij.ide.projectView.{PresentationData, ViewSettings}
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import org.jetbrains.plugins.scala.lang.psi.api.toplevel.typedef.ScTypeDefinition

import scala.jdk.CollectionConverters._

/**
 * Displays a Scala type definition in the Project View. A matching top-level class can supply the row
 * for its entire source file, for example when Java's Project View provider promotes the class from that file.
 *
 * @param definition the Scala type shown by this node
 * @param nestedFiles Project View nodes for sibling files grouped beneath this row. See [[Node.replacing]].
 * @param project the project that owns the node
 * @param settings the settings for the current view
 */
private[projectView] abstract class CustomDefinitionNode(
  definition: ScTypeDefinition,
  nestedFiles: Seq[Node]
)(implicit
  project: Project,
  settings: ViewSettings
) extends ClassTreeNode(project, definition, settings, nestedFiles.asJava) with IconableNode {

  myName = definition.name

  /**
   * Checks whether this row or a sibling file row grouped beneath it represents the requested file.
   *
   * @param file the file sought by the Project View
   * @return whether Project View traversal can find the file via this node
   */
  override def contains(file: VirtualFile): Boolean =
    super.contains(file) || nestedFilesContain(nestedFiles, file)

  override def updateImpl(data: PresentationData): Unit = validValue match {
    case Some(definition) => data.setPresentableText(definition.name)
    case _ => super.updateImpl(data)
  }

  protected final def validValue: Option[ScTypeDefinition] = getValue match {
    case definition: ScTypeDefinition if definition.isValid => Some(definition)
    case _ => None
  }
}
