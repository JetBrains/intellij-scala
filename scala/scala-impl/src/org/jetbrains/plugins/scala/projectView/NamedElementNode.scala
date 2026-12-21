package org.jetbrains.plugins.scala.projectView

import com.intellij.ide.projectView.impl.nodes.{AbstractPsiBasedNode, FileNodeWithNestedFileNodes}
import com.intellij.ide.projectView.{PresentationData, ViewSettings}
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import org.jetbrains.plugins.scala.lang.psi.api.toplevel.ScNamedElement
import org.jetbrains.plugins.scala.project.ProjectContext

import java.util
import javax.swing.Icon
import scala.jdk.CollectionConverters._

/**
 * Displays a Scala declaration by name. The declaration can also stand in for a file, for example for a matching type alias.
 *
 * @param element the declaration represented by the node
 * @param nestedFiles Project View nodes for sibling files grouped beneath this row when the declaration represents a file.
 *                    See [[Node.replacing]].
 * @param project the project context for the declaration
 * @param settings the settings for the current view
 */
private class NamedElementNode(
  element: ScNamedElement,
  nestedFiles: Seq[Node] = Seq.empty
)(implicit
  project: ProjectContext,
  settings: ViewSettings
) extends AbstractPsiBasedNode[ScNamedElement](project, element, settings) with IconableNode with FileNodeWithNestedFileNodes {

  override protected def extractPsiFromValue: PsiElement = getValue

  /** Returns the grouped sibling file nodes retained from the original file row, if any. */
  override def getNestedFileNodes: util.Collection[Node] = nestedFiles.asJava

  /**
   * Checks whether the file is the declaration's source file or appears in a grouped sibling row.
   *
   * @param file the file sought by the Project View
   * @return whether Project View traversal can find the file via this node
   */
  override def contains(file: VirtualFile): Boolean =
    super.contains(file) || nestedFilesContain(nestedFiles, file)

  /** Returns the grouped sibling file nodes as the only Project View children of this row. */
  override protected def getChildrenImpl: util.Collection[Node] = getNestedFileNodes

  override protected def updateImpl(data: PresentationData): Unit =
    Option(getValue).filter(_.isValid).foreach(it => data.setPresentableText(it.name))

  override def getIcon(flags: Int): Icon = element.getIcon(flags)
}
