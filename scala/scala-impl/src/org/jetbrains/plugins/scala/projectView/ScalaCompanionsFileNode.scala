package org.jetbrains.plugins.scala.projectView

import com.intellij.ide.projectView.impl.nodes.{FileNodeWithNestedFileNodes, PsiFileNode}
import com.intellij.ide.projectView.{PresentationData, ViewSettings}
import com.intellij.ide.util.treeView.AbstractTreeNode
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Queryable
import com.intellij.openapi.vfs.VirtualFile
import org.jetbrains.plugins.scala.extensions.PsiModifierListOwnerExt
import org.jetbrains.plugins.scala.icons.Icons
import org.jetbrains.plugins.scala.lang.psi.api.statements.ScTypeAlias
import org.jetbrains.plugins.scala.lang.psi.api.toplevel.typedef._
import org.jetbrains.plugins.scala.util.ScalaElementPresentationUtil

import java.util
import javax.swing.Icon
import scala.jdk.CollectionConverters._

/**
 * Represents a file containing a companion pair as a single Project View node when Show Members is disabled.
 * Sibling files grouped by File Nesting appear under the shared row.
 *
 * @param project the project that owns the node
 * @param delegate the type definition that supplies the file, name, and companion icon
 * @param settings the settings for the current view
 * @param nestedFiles Project View nodes for sibling files grouped beneath the shared row. See [[Node.replacing]].
 */
final class ScalaCompanionsFileNode(
  project: Project,
  delegate: ScTypeDefinitionLike,
  settings: ViewSettings,
  nestedFiles: Seq[AbstractTreeNode[?]],
) extends PsiFileNode(
  project,
  delegate.getContainingFile,
  settings
) with IconableNode with FileNodeWithNestedFileNodes {

  /**
   * Creates a companion node for a file with no grouped sibling rows.
   *
   * @param project the project that owns the node
   * @param delegate the type definition that supplies the file, name, and companion icon
   * @param settings the settings for the current view
   */
  @deprecated("Use the constructor with a `nestedFiles` argument, passing `Seq.empty` for an empty list.", "2026.3")
  def this(
    project: Project,
    delegate: ScTypeDefinitionLike,
    settings: ViewSettings
  ) = this(project, delegate, settings, Seq.empty)

  override def toTestString(ignoredPrintInfo: Queryable.PrintInfo): String = getTestPresentation

  //noinspection ScalaDeprecation
  //This method is deprecated but still is used in project view tests
  //(com.intellij.projectView.BaseProjectViewTestCase)
  override def getTestPresentation: String = {
    val kind = delegate match {
      case _: ScEnum => "enum"
      case _: ScClass => "class"
      case _: ScTrait => "trait"
      case _: ScTypeAlias => "type"
      case _: ScObject => "object"
    }
    s"ScalaCompanionsFileNode: $kind ${delegate.name}"
  }

  override def getIcon(flags: Int): Icon = {
    val icon = baseCompanionIcon
    val layerFlags = ScalaElementPresentationUtil.getBaseLayerFlags(delegate, flags)
    ScalaElementPresentationUtil.getIconWithLayeredFlags(delegate, flags, icon, layerFlags)
  }

  private def baseCompanionIcon: Icon = delegate match {
    case _: ScTrait                          => Icons.TRAIT_AND_OBJECT
    case _: ScEnum                           => Icons.ENUM_AND_OBJECT
    case _: ScTypeAlias                      => Icons.TYPE_AND_OBJECT
    case c: ScClass if c.hasAbstractModifier => Icons.ABSTRACT_CLASS_AND_OBJECT
    case _                                   => Icons.CLASS_AND_OBJECT
  }

  /** Returns whether there are no sibling file rows grouped beneath the companion pair. */
  override def isAlwaysLeaf: Boolean = nestedFiles.isEmpty

  /** Returns the grouped sibling file nodes retained from the original file row. */
  override def getNestedFileNodes: util.Collection[Node] = nestedFiles.asJava

  /**
   * Checks whether the file is the companion pair's source file or appears in a grouped sibling row.
   *
   * @param file the file sought by the Project View
   * @return whether Project View traversal can find the file via this node
   */
  override def contains(file: VirtualFile): Boolean =
    super.contains(file) || nestedFilesContain(nestedFiles, file)

  /** Returns the grouped sibling file nodes as the Project View children of the collapsed companion pair. */
  override def getChildrenImpl: util.Collection[Node] = getNestedFileNodes

  override def updateImpl(data: PresentationData): Unit = {
    super.updateImpl(data)
    setIcon(data)
    data.setPresentableText(delegate.name)
  }
}
