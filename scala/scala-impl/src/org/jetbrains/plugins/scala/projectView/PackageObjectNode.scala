package org.jetbrains.plugins.scala.projectView

import com.intellij.ide.projectView.{PresentationData, ViewSettings}
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.io.FileUtil.getNameWithoutExtension
import com.intellij.ui.SimpleTextAttributes
import org.jetbrains.plugins.scala.extensions._
import org.jetbrains.plugins.scala.lang.psi.api.toplevel.typedef.ScTypeDefinition
import org.jetbrains.plugins.scala.settings.ScalaProjectSettings

/**
 * Displays a package object using the project's package grouping preference for its label and sort order.
 *
 * @param definition the package object represented by the node
 * @param nestedFiles Project View nodes for sibling files grouped beneath this row. See [[Node.replacing]].
 * @param project the project whose package grouping preference applies
 * @param settings the settings for the current view
 */
private[projectView] class PackageObjectNode(
  definition: ScTypeDefinition,
  nestedFiles: Seq[Node]
)(implicit
  project: Project,
  settings: ViewSettings
) extends TypeDefinitionNode(definition, nestedFiles) {

  override def getTypeSortWeight(sortByType: Boolean): Int =
    if (groupWithPackage) 2 else 4 // PsiDirectoryNode.getTypeSortWeight == 3

  private def groupWithPackage: Boolean =
    ScalaProjectSettings.getInstance(myProject).isGroupPackageObjectWithPackage

  override def update(data: PresentationData): Unit = {
    super.update(data)

    if (!groupWithPackage && definition.isValid) {
      data.clearText()
      Option(definition.getContainingFile).foreach { file =>
        //noinspection ScalaExtractStringToBundle,ReferencePassedToNls
        data.addText(getNameWithoutExtension(file.name) + " ", SimpleTextAttributes.REGULAR_ATTRIBUTES)
      }
    }
  }
}
