package org.jetbrains.plugins.scala.projectView

import com.intellij.ide.projectView.ViewSettings
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiClass
import org.jetbrains.plugins.scala.lang.psi.api.toplevel.typedef.{ScEnum, ScTypeDefinition}
import org.jetbrains.plugins.scala.lang.psi.light.PsiClassWrapper

import java.util
import javax.swing.Icon
import scala.jdk.CollectionConverters._

/**
 * Displays a Scala type and renders its source members with Scala-specific nodes when Show Members is enabled.
 *
 * @param definition the Scala type represented by the node
 * @param nestedFiles Project View nodes for sibling files grouped beneath this row when the type represents a file.
 *                    See [[Node.replacing]].
 * @param project the project that owns the node
 * @param settings the settings for the current view
 */
private[projectView] class TypeDefinitionNode(
  definition: ScTypeDefinition,
  nestedFiles: Seq[Node] = Seq.empty
)(implicit
  project: Project,
  settings: ViewSettings
) extends CustomDefinitionNode(definition, nestedFiles) {

  override final def getIcon(flags: Int): Icon = definition.getIcon(flags)

  override def getTitle: String =
    validValue.fold(super.getTitle)(_.qualifiedName)

  /**
   * Returns the grouped sibling file nodes followed by Scala members when Show Members is enabled.
   * With members hidden, the platform class node supplies the children.
   */
  override def getChildrenImpl: util.Collection[Node] =
    if (settings.isShowMembers)
      (nestedFiles ++ validValue.toSeq.flatMap(childrenOf)).asJava
    else
      super.getChildrenImpl

  /**
   * Builds the child nodes for the source members of a valid Scala type.
   *
   * @param value the type to expand
   * @return enum cases, if present, followed by the remaining member nodes
   */
  private def childrenOf(value: ScTypeDefinition): Seq[Node] = {
    val enumCasesNodes = value match {
      case scEnum: ScEnum => scEnum.cases.map(new NamedElementNode(_))
      case _              => Nil
    }

    val memberNodes: Seq[Node] = value.members.flatMap(buildMemberNodes)
    enumCasesNodes ++ memberNodes
  }

  override def getPsiClass: PsiClass =
    validValue.filter(_.isObject)
      .fold(super.getPsiClass) { definition =>
        new PsiClassWrapper(definition, definition.qualifiedName, definition.name)
      }
}
