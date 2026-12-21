package org.jetbrains.plugins.scala
package projectView

import com.intellij.ide.projectView.impl.nodes.{FileNodeWithNestedFileNodes, PsiFileNode}
import com.intellij.ide.projectView.{PresentationData, ViewSettings}
import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import org.jetbrains.plugins.scala.icons.Icons
import org.jetbrains.plugins.scala.lang.psi.api.ScalaFile
import org.jetbrains.plugins.scala.tasty.TastyFileType

import java.{util => ju}
import javax.swing.Icon

/**
 * Displays a Scala file in the Project View. File Nesting can group sibling file rows beneath this row.
 * Show Members adds rows for Scala declarations.
 *
 * @param file the Scala file represented by the node
 * @param nestedFiles Project View nodes for sibling files grouped beneath this row. See [[Node.replacing]].
 * @param project the project that owns the node
 * @param settings the settings for the current view
 */
private[projectView] sealed abstract class FileNode(
  protected val file: ScalaFile,
  nestedFiles: Seq[Node]
)(implicit
  project: Project,
  settings: ViewSettings
) extends PsiFileNode(project, file, settings) with IconableNode with FileNodeWithNestedFileNodes {

  import scala.jdk.CollectionConverters._

  /** Returns the grouped sibling file nodes for providers that replace this row later in the pipeline. */
  override def getNestedFileNodes: ju.Collection[Node] = nestedFiles.asJava

  /**
   * Checks whether this row or a sibling file row grouped beneath it represents the requested file.
   *
   * @param file the file sought by the Project View
   * @return whether Project View traversal can find the file via this node
   */
  override def contains(file: VirtualFile): Boolean =
    super.contains(file) || nestedFilesContain(nestedFiles, file)

  /** Returns the grouped sibling file nodes, followed by the Scala member nodes when Show Members is enabled. */
  override def getChildrenImpl: ju.Collection[Node] =
    if (settings.isShowMembers)
      (nestedFiles ++ file.members.flatMap(buildMemberNodes(_))).asJava
    else
      getNestedFileNodes

  override protected def updateImpl(data: PresentationData): Unit = {
    super.updateImpl(data)
    setIcon(data)
  }
}

/** File-level Project View nodes for Scala sources, Scala dialects, and Mill build files. */
private[projectView] object FileNode {

  /**
   * Displays a regular Scala file with the Scala icon and a name without its file extension.
   *
   * @param file the Scala source or compiled Scala file
   * @param nestedFiles Project View nodes for sibling files grouped beneath this row. See [[Node.replacing]].
   * @param project the project that owns the node
   * @param settings the settings for the current view
   */
  final class ScalaFileNode(
    override protected val file: ScalaFile,
    nestedFiles: Seq[Node]
  )(implicit
    project: Project,
    settings: ViewSettings
  ) extends FileNode(file, nestedFiles) {

    override def getIcon(flags: Int): Icon = ScalaFileType.INSTANCE.getIcon

    override protected def updateImpl(data: PresentationData): Unit = {
      super.updateImpl(data)

      val presentableText = file.getName
        .stripSuffix(ScalaFileType.INSTANCE.getExtensionWithDot)
        .stripSuffix("$package." + TastyFileType.getDefaultExtension) // Compiled top-level definitions

      data.setPresentableText(presentableText)
    }
  }

  /**
   * Displays a Scala dialect file using its own file type's icon.
   *
   * @param file the file represented by the node
   * @param fileType the dialect or file type that supplies the icon
   * @param nestedFiles Project View nodes for sibling files grouped beneath this row. See [[Node.replacing]].
   * @param project the project that owns the node
   * @param settings the settings for the current view
   */
  final class DialectFileNode(
    override protected val file: ScalaFile,
    fileType: FileType,
    nestedFiles: Seq[Node]
  )(implicit
    project: Project,
    settings: ViewSettings
  ) extends FileNode(file, nestedFiles) {

    override def getIcon(flags: Int): Icon = fileType.getIcon
  }

  /**
   * Displays a Mill build file with the Mill icon.
   *
   * @param file the build file represented by the node
   * @param nestedFiles Project View nodes for sibling files grouped beneath this row. See [[Node.replacing]].
   * @param project the project that owns the node
   * @param settings the settings for the current view
   */
  final class MillFileNode(
    override protected val file: ScalaFile,
    nestedFiles: Seq[Node]
  )(implicit
    project: Project,
    settings: ViewSettings
  ) extends FileNode(file, nestedFiles) {

    override def getIcon(flags: Int): Icon = Icons.MILL_FILE
  }
}
