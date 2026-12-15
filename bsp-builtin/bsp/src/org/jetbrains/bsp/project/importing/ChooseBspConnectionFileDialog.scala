package org.jetbrains.bsp.project.importing

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.ui.TitledSeparator
import com.intellij.ui.components.JBList
import com.intellij.uiDesigner.core.GridLayoutManager
import com.intellij.util.ui.JBUI
import org.jetbrains.bsp.BspBundle
import org.jetbrains.bsp.project.importing.ChooseBspConnectionFileDialog.TitleBarPadding
import org.jetbrains.bsp.project.importing.bspConfigSteps.{ServerChoice, addTitledComponent, withTooltip}
import org.jetbrains.bsp.settings.BspProjectSettings.AutoConfig

import java.awt.Dimension
import javax.swing.{JComponent, JPanel, ListSelectionModel}
import scala.jdk.CollectionConverters.*

/**
 * Asks which BSP connection file, or Bloop, to use when a project with several connection files
 * is opened or linked without the import wizard.
 *
 * @param choices labelled entries, see [[bspConfigSteps.serverChoices]]
 */
private[importing] final class ChooseBspConnectionFileDialog(
  project: Project,
  choices: List[(String, ServerChoice)]
) extends DialogWrapper(project) {

  private val list = new JBList[String](choices.map(_._1).asJava)

  list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION)
  list.setSelectedIndex(0)
  // Ctrl-click clears the selection. OK without a chosen entry would silently act like Cancel.
  list.addListSelectionListener(_ => setOKActionEnabled(!list.isSelectionEmpty))
  setTitle(BspBundle.message("bsp.config.steps.choose.config.title"))
  init()

  def selectedChoice: Option[ServerChoice] =
    choices.lift(list.getSelectedIndex).map(_._2)

  override def createCenterPanel(): JComponent = {
    val panel = new JPanel(new GridLayoutManager(3, 1)) {
      // Short list entries make the dialog so narrow that its window title is cut off
      override def getPreferredSize: Dimension = {
        val size = super.getPreferredSize
        val titleWidth = getFontMetrics(getFont).stringWidth(ChooseBspConnectionFileDialog.this.getTitle)
        new Dimension(size.width.max(titleWidth + JBUI.scale(TitleBarPadding)), size.height)
      }
    }
    val title = withTooltip(
      new TitledSeparator(BspBundle.message("bsp.config.steps.choose.config.title")),
      BspBundle.message("bsp.config.steps.choose.config.title.tooltip")
    )
    addTitledComponent(panel, title, list, 0, shouldAddSpacer = true)
    panel
  }

  override def getPreferredFocusedComponent: JComponent = list
}

private[importing] object ChooseBspConnectionFileDialog {

  /**
   * Extra width, in unscaled pixels, for the window buttons next to the title.
   * On macOS the buttons are on the left and the title is centred, so the title needs this room on both sides.
   */
  private val TitleBarPadding = 160

  /**
   * Asks which entry to use. Returns the chosen [[ServerChoice]], or `None` if the user cancels.
   * Without a UI (headless mode, unit tests) nobody can answer, so it keeps [[AutoConfig]].
   */
  def show(project: Project, choices: List[(String, ServerChoice)]): Option[ServerChoice] = {
    val application = ApplicationManager.getApplication
    if (application.isHeadlessEnvironment || application.isUnitTestMode) Some(ServerChoice(AutoConfig, None))
    else {
      val dialog = new ChooseBspConnectionFileDialog(project, choices)
      if dialog.showAndGet() then dialog.selectedChoice else None
    }
  }
}
