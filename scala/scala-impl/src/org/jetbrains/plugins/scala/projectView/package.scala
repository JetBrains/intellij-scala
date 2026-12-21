package org.jetbrains.plugins.scala

import com.intellij.ide.projectView.{ProjectViewNode, ViewSettings}
import com.intellij.ide.projectView.impl.nodes.FileNodeWithNestedFileNodes
import com.intellij.ide.util.treeView.AbstractTreeNode
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.io.FileUtilRt
import com.intellij.openapi.vfs.VirtualFile
import org.jetbrains.plugins.scala.lang.psi.api.ScalaFile
import org.jetbrains.plugins.scala.lang.psi.api.statements.{ScExtension, ScValueOrVariable}
import org.jetbrains.plugins.scala.lang.psi.api.toplevel.ScNamedElement
import org.jetbrains.plugins.scala.lang.psi.api.toplevel.typedef.{ScMember, ScTypeDefinition}

import javax.swing.Icon
import scala.jdk.CollectionConverters._

/** Shared node types and factories for the Scala Project View. */
package object projectView {

  private[projectView] type Node = AbstractTreeNode[?]

  /** Selects the presentation of a Scala file for tree replacement and icon lookup. */
  private[projectView] object Node {

    import FileNode._

    /**
     * Rebuilds a Scala file's Project View row while retaining the sibling file rows grouped below it by File Nesting.
     *
     * == File Nesting ==
     *
     * IntelliJ IDEA's [[https://www.jetbrains.com/help/idea/file-nesting-dialog.html File Nesting]] feature groups
     * sibling files in the Project View. Each rule specifies a parent file suffix and a child file suffix.
     * Files in the same directory are grouped when the part of their names before those suffixes matches.
     * For example, a rule with parent suffix `.scala` and child suffix `.json` displays `Example.json`
     * beneath `Example.scala`. Both files stay in the same directory on disk.
     *
     * The platform groups the rows before the Scala provider runs. It may also promote a matching top-level
     * class to represent the source file's row. [[FileNodeWithNestedFileNodes]] carries the grouped rows
     * between providers in either case. A replacement must keep those rows because File Nesting has
     * already removed them from the directory-level list.
     *
     * See SCL-20262 for a reported Scala example. `ScalaProjectViewTest.fileNesting` exercises its rule.
     *
     * @param file the Scala file to display
     * @param original the file node or promoted class node being replaced
     * @param project the project that owns the replacement node
     * @param settings the settings for the current view
     * @return the replacement node with any grouped sibling file nodes carried over
     */
    def replacing(file: ScalaFile, original: Node)
                 (implicit project: Project, settings: ViewSettings): Node & IconableNode = {
      val nestedFiles = original match {
        case node: FileNodeWithNestedFileNodes => node.getNestedFileNodes.asScala.toSeq
        case _ => Seq.empty
      }
      create(file, nestedFiles)
    }

    /**
     * Computes the file icon using PSI and icon flags alone.
     *
     * @param file the Scala file whose icon is requested
     * @param flags the platform icon flags
     * @return the icon selected for the file's type and declarations
     */
    def iconFor(file: ScalaFile, flags: Int): Icon =
      create(file, Seq.empty)(using null, null).getIcon(flags)

    /**
     * Creates a file-level or definition-level node for a Scala file.
     *
     * @param file the Scala file to display
     * @param nestedFiles Project View nodes for sibling files grouped under this file's row. See [[Node.replacing]].
     * @param project the project that owns the node, which may be absent during icon lookup
     * @param settings the settings for the current view, which may be absent during icon lookup
     * @return the Scala node that represents the file and retains the grouped sibling file nodes
     */
    private def create(file: ScalaFile, nestedFiles: Seq[Node])
                      (implicit project: Project, settings: ViewSettings): Node & IconableNode = {
      val fileType = file.getFileType
      val isMill = isMillFile(file)
      fileType match {
        case _ if isMill =>
          new MillFileNode(file, nestedFiles)
        case ScalaFileType.INSTANCE =>
          val fileKind = FileKind.getForFile(file)
          val node = fileKind.flatMap(_.nodeWithNestedFiles(nestedFiles))
          node.getOrElse(new ScalaFileNode(file, nestedFiles))
        case fileType               =>
          new DialectFileNode(file, fileType, nestedFiles)
      }
    }

    private def isMillFile(file: ScalaFile):Boolean = {
      val vf = file.getVirtualFile
      if (vf == null) return false
      FileUtilRt.extensionEquals(vf.getPath, "mill")
    }
  }

  /**
   * Searches the sibling file rows grouped under a source file's row using the Project View's containment checks.
   *
   * @param nestedFiles Project View nodes for sibling files grouped by File Nesting
   * @param file the file sought by the Project View
   * @return whether any nested Project View node contains the file
   */
  private[projectView] def nestedFilesContain(nestedFiles: Seq[Node], file: VirtualFile): Boolean =
    nestedFiles.exists {
      case node: ProjectViewNode[?] => node.contains(file)
      case _ => false
    }

  private[projectView] def buildMemberNodes(member: ScMember)
                                           (implicit project: Project, settings: ViewSettings): Seq[Node] = member match {
    case definition: ScTypeDefinition =>
      Seq(new TypeDefinitionNode(definition))
    case element: ScNamedElement =>
      Seq(new NamedElementNode(element))
    case value: ScValueOrVariable =>
      value.declaredElements.map(new NamedElementNode(_))
    case extension: ScExtension =>
      Seq(new ExtensionNode(extension))
    case _ =>
      Seq.empty
  }
}
