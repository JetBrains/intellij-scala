package org.jetbrains.plugins.scala.projectView

import com.intellij.ide.projectView.ViewSettings
import com.intellij.ide.util.treeView.AbstractTreeNode
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.io.FileUtilRt.getNameWithoutExtension
import org.jetbrains.plugins.scala.lang.psi.api.ScalaFile
import org.jetbrains.plugins.scala.lang.psi.api.statements.ScTypeAlias
import org.jetbrains.plugins.scala.lang.psi.api.toplevel.ScNamedElement
import org.jetbrains.plugins.scala.lang.psi.api.toplevel.typedef._
import org.jetbrains.plugins.scala.lang.refactoring.util.ScalaNamesUtil.clean

/**
 * A way to display a Scala file using a representative definition, such as a package object or a companion pair.
 */
sealed trait FileKind {
  protected val delegate: ScTypeDefinitionLike

  final type MyIconableNode = Node & IconableNode

  private[scala] final def representative: ScTypeDefinitionLike = delegate

  /**
   * Creates the specialized Project View node for a file with no grouped sibling rows.
   *
   * @param project the project that owns the node
   * @param settings the settings for the current view
   * @return the specialized node, or [[None]] when the view should display the file and its members separately
   */
  @deprecated("Use `nodeWithNestedFiles`, passing `Seq.empty` when there are no nested file nodes.", "2026.3")
  def node(implicit
    project: Project,
    settings: ViewSettings
  ): Option[MyIconableNode] =
    nodeWithNestedFiles(Seq.empty)

  /**
   * Creates the specialized Project View node for this file kind.
   *
   * @param nestedFiles Project View nodes for sibling files grouped under this file's row. See [[Node.replacing]].
   * @param project the project that owns the node
   * @param settings the settings for the current view, which may be absent during icon lookup
   * @return the specialized node, or [[None]] when the view should display the file and its members separately
   */
  def nodeWithNestedFiles(
    nestedFiles: Seq[AbstractTreeNode[?]]
  )(implicit
    project: Project,
    settings: ViewSettings
  ): Option[MyIconableNode]
}

/** Recognizes the Scala file shapes that have a specialized Project View presentation. */
object FileKind {
  import org.jetbrains.plugins.scala.extensions._

  def getForFile(file: ScalaFile): Option[FileKind] = {
    val fileName = clean(getNameWithoutExtension(file.name))

    def matchesFileName(definition: ScNamedElement): Boolean =
      clean(definition.name) == fileName

    def bothMatchFileName(first: ScNamedElement, second: ScNamedElement): Boolean =
      first.name == second.name && clean(first.name) == fileName

    val members = file.members
    val typeDefinitions = members.collect {
      case td: ScTypeDefinitionLike if td.canHaveCompanion => td
    }
    val hasTopLevelNonTypeDefinitions = typeDefinitions.size != members.size
    if (hasTopLevelNonTypeDefinitions)
      None
    else
      typeDefinitions.toList match {
        case (definition: ScObject) :: Nil if definition.isPackageObject =>
          Some(PackageObject(definition))
        case (definition: ScTypeDefinitionLike) :: Nil if matchesFileName(definition) && definition.canHaveCompanion =>
          Some(TypeDefinition(definition))
        case (first@(_: ScClass | _: ScTrait | _: ScEnum | _: ScTypeAlias)) :: (second: ScObject) :: Nil if bothMatchFileName(first, second) =>
          Some(CompanionsFileKind(first, second))
        case (first: ScObject) :: (second@(_: ScClass | _: ScTrait | _: ScEnum | _: ScTypeAlias)) :: Nil if bothMatchFileName(first, second) =>
          Some(CompanionsFileKind(second, first))
        case _ => None
      }
  }

  /**
   * Displays a file using its package object.
   *
   * @param delegate the file's sole package object
   */
  private case class PackageObject(
    override protected val delegate: ScObject
  ) extends FileKind {

    /** @inheritdoc */
    override def nodeWithNestedFiles(
      nestedFiles: Seq[Node]
    )(implicit
      project: Project,
      settings: ViewSettings
    ): Option[MyIconableNode] =
      Some(new PackageObjectNode(delegate, nestedFiles))
  }

  /**
   * Displays a file using its sole type definition when their names match.
   *
   * @param delegate the type definition that represents the file
   */
  private case class TypeDefinition(
    override protected val delegate: ScTypeDefinitionLike
  ) extends FileKind {

    /** @inheritdoc */
    override def nodeWithNestedFiles(
      nestedFiles: Seq[Node]
    )(implicit
      project: Project,
      settings: ViewSettings
    ): Option[MyIconableNode] =
      delegate match {
        case td: ScTypeDefinition => Some(new TypeDefinitionNode(td, nestedFiles))
        case td => Some(new NamedElementNode(td, nestedFiles))
      }
  }

  /**
   * Displays two companions as one file node while Show Members is disabled.
   *
   * @param delegate the type definition used for the shared name and icon
   * @param companionObject the matching source object
   */
  private final case class CompanionsFileKind(
    override protected val delegate: ScTypeDefinitionLike,
    protected val companionObject: ScObject
  ) extends FileKind {

    /** @inheritdoc */
    override def nodeWithNestedFiles(
      nestedFiles: Seq[Node]
    )(implicit
      project: Project,
      settings: ViewSettings
    ): Option[MyIconableNode] =
      if (settings != null && settings.isShowMembers)
        None
      else
        Some(new ScalaCompanionsFileNode(project, delegate, settings, nestedFiles))
  }
}
