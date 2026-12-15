package org.jetbrains.bsp.project.importing

import ch.epfl.scala.bsp4j.BspConnectionDetails
import com.intellij.ide.util.projectWizard.{ModuleWizardStep, WizardContext}
import com.intellij.openapi.progress.{ProgressIndicator, Task}
import com.intellij.openapi.project.Project
import com.intellij.openapi.projectRoots.{JavaSdk, Sdk, SdkTypeId}
import com.intellij.openapi.roots.ui.configuration.JdkComboBox
import com.intellij.openapi.roots.ui.configuration.projectRoot.ProjectSdksModel
import com.intellij.openapi.util.{Condition, NlsContexts}
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.platform.eel.provider.EelProviderUtil
import com.intellij.ui.TitledSeparator
import com.intellij.ui.components.JBList
import com.intellij.uiDesigner.core.{GridConstraints, GridLayoutManager, Spacer}
import com.intellij.util.ui.{JBUI, UI}
import org.jetbrains.annotations.Nls
import org.jetbrains.bsp.project.importing.BspSetupConfigStep.BspConfigSetupTask
import org.jetbrains.bsp.project.importing.bspConfigSteps.*
import org.jetbrains.bsp.project.importing.setup.{BspConfigSetup, BspSetupProvider, NoConfigSetup, SbtConfigSetup}
import org.jetbrains.bsp.protocol.BspConnectionConfig
import org.jetbrains.bsp.settings.BspProjectSettings.*
import org.jetbrains.bsp.settings.PreImportConfig
import org.jetbrains.bsp.settings.PreImportConfig.*
import org.jetbrains.bsp.{BspBundle, BspJdkUtil, BspUtil}
import org.jetbrains.plugins.scala.build.IndicatorReporter
import org.jetbrains.plugins.scala.project.external.SdkUtils
import org.jetbrains.sbt.SbtUtil.*
import org.jetbrains.sbt.project.SbtProjectImportProvider
import org.jetbrains.sbt.{SbtUtil, SbtVersion}

import java.awt.{GridBagConstraints, GridBagLayout}
import java.nio.file.Path
import javax.swing.{DefaultListModel, JComponent, JLabel, JPanel, ListSelectionModel}
import scala.annotation.nowarn

object bspConfigSteps {

  sealed abstract class ConfigSetup
  case object NoSetup extends ConfigSetup
  case object SbtSetup extends ConfigSetup
  case object BloopSetup extends ConfigSetup
  case object BloopSbtSetup extends ConfigSetup
  case object MillSetup extends ConfigSetup
  case object ScalaCliSetup extends ConfigSetup

  private[importing] def configChoiceName(configs: ConfigSetup) = configs match {
    case NoSetup => BspBundle.message("bsp.config.steps.choice.no.setup")
    case SbtSetup => BspBundle.message("bsp.config.steps.choice.sbt")
    case BloopSetup => BspBundle.message("bsp.config.steps.choice.bloop")
    case BloopSbtSetup => BspBundle.message("bsp.config.steps.choice.sbt.with.bloop")
    case MillSetup => BspBundle.message("bsp.config.steps.choice.mill")
    case ScalaCliSetup => BspBundle.message("bsp.config.steps.choice.scalaCli")
  }

  private[importing] def configName(config: BspConnectionDetails) =
    s"${config.getName} ${config.getVersion}"

  /** Label of a connection file in a chooser. The file name tells apart files that launch the same server. */
  private[importing] def connectionFileLabel(file: Path, details: BspConnectionDetails): String =
    s"${configName(details)} (${file.getFileName})"

  /**
   * What choosing an entry of a connection chooser saves.
   *
   * @param preImportConfig `None` keeps the current pre-import task
   */
  private[importing] final case class ServerChoice(serverConfig: BspServerConfig, preImportConfig: Option[PreImportConfig])

  /**
   * Returns the labelled entries of a connection chooser: the given connection files, then the Bloop setups
   * of the workspace ([[BloopSetup]], [[BloopSbtSetup]]). Bloop is offered only next to at least 2 files:
   * with 1 file, that file is used without asking, and with none, the setup step offers Bloop.
   */
  private[importing] def serverChoices(
    workspace: Path,
    files: List[(Path, BspConnectionDetails)]
  ): List[(String, ServerChoice)] = {
    val fileChoices = files.map((file, details) => connectionFileLabel(file, details) -> ServerChoice(BspConfigFile(file), None))
    val bloopChoices =
      if (files.size < 2) Nil
      else workspaceSetupChoices(workspace).collect {
        case BloopSetup => configChoiceName(BloopSetup) -> ServerChoice(BloopConfig, Some(NoPreImport))
        case BloopSbtSetup => configChoiceName(BloopSbtSetup) -> ServerChoice(BloopConfig, Some(BloopSbtPreImport))
      }
    fileChoices ++ bloopChoices
  }

  private[importing] def withTooltip(component: JComponent, @Nls tooltip: String) =
    UI.PanelFactory.panel(component).withTooltip(tooltip).createPanel(): @nowarn("cat=deprecation")

  private[importing] def addTitledComponent(parent: JComponent, title: JComponent, component: JComponent, row: Int, shouldAddSpacer: Boolean): Int = {
    val titleConstraints = new GridConstraints()
    titleConstraints.setRow(row)
    titleConstraints.setFill(GridConstraints.FILL_HORIZONTAL)
    parent.add(title, titleConstraints)

    val listConstraints = new GridConstraints()
    listConstraints.setRow(row + 1)
    listConstraints.setFill(GridConstraints.FILL_BOTH)
    listConstraints.setIndent(1)
    parent.add(component, listConstraints)
    if (shouldAddSpacer) {
      addSpacer(parent, row + 2)
    } else {
      row + 2
    }
  }

  private[importing] def addSpacer(parent: JComponent, row: Int): Int = {
    val spacer = new Spacer()
    val spacerConstraints = new GridConstraints()
    spacerConstraints.setRow(row)
    spacerConstraints.setVSizePolicy(GridConstraints.SIZEPOLICY_WANT_GROW | GridConstraints.SIZEPOLICY_CAN_GROW)
    parent.add(spacer, spacerConstraints)
    row +1
  }

  def configSetupChoices(workspace: Path): List[ConfigSetup] = {
    val workspaceConfigs = workspaceSetupChoices(workspace)
    if (workspaceConfigs.nonEmpty) workspaceConfigs
    else List(NoSetup)
  }

  def configureBuilder(
    jdk: Sdk,
    builder: BspProjectImportBuilder,
    workspace: Path,
    configSetup: ConfigSetup
  ): BspConfigSetup = {
    val BuilderConfigurationParameters(
      setup: BspConfigSetup,
      preImportConfig: Option[PreImportConfig],
      serverConfig: Option[BspServerConfig]
    ) = getBuilderConfigurationParameters(jdk, workspace, configSetup)

    preImportConfig.foreach(builder.setPreImportConfig)
    serverConfig.foreach(builder.setServerConfig)

    setup
  }

  case class BuilderConfigurationParameters(
    bspConfigSetup: BspConfigSetup,
    preImportConfig: Option[PreImportConfig],
    serverConfig: Option[BspServerConfig]
  )

  /**
   * Computes [[BuilderConfigurationParameters]] for initial project setup/wizard flows.
   * If exactly one BSP config file exists, it returns early with `NoConfigSetup` pointing to that file.
   *
   * If several BSP config files exist, the user chooses one of them ([[BspChooseConfigStep]] in the wizard,
   * [[ChooseBspConnectionFileDialog]] on Open/Link). Nothing is generated, and the server config is left unchanged,
   * so the build tool does not override the chosen file.
   *
   * @todo the requirement for the JDK to be present seems unnecessary for all use cases.
   *       For example, Mill or Scala CLI config setups don't require the JDK.
   */
  def getBuilderConfigurationParameters(
    jdk: Sdk,
    workspace: Path,
    configSetup: ConfigSetup
  ): BuilderConfigurationParameters = {
    val workspaceBspConfigs = BspConnectionConfig.workspaceBspConfigs(workspace)

    val (setup, preImport, server) =
      if workspaceBspConfigs.size == 1 then
        (NoConfigSetup, Some(NoPreImport), Some(BspConfigFile(workspaceBspConfigs.head._1)))
      else if workspaceBspConfigs.size > 1 then
        (NoConfigSetup, Some(NoPreImport), None)
      else
        computeConfigurationTuple(jdk, workspace, configSetup)

    BuilderConfigurationParameters(setup, preImport, server)
  }

  private def computeConfigurationTuple(
    jdk: Sdk,
    workspace: Path,
    configSetup: ConfigSetup
  ): (BspConfigSetup, Option[PreImportConfig], Option[BspServerConfig]) =
    configSetup match {
      case bspConfigSteps.NoSetup =>
        (NoConfigSetup, Some(AutoPreImport), Some(AutoConfig))
      case bspConfigSteps.BloopSetup =>
        (NoConfigSetup, Some(NoPreImport), Some(BloopConfig))
      case bspConfigSteps.BloopSbtSetup =>
        (NoConfigSetup, Some(BloopSbtPreImport), Some(BloopConfig))
      case bspConfigSteps.SbtSetup =>
        (SbtConfigSetup(workspace, jdk), Some(NoPreImport), None) // server config to be set in next step
      case bspConfigSteps.MillSetup =>
        val configSetup = BspSetupProvider.getBspConfigSetup(workspace, MillSetup).getOrElse(NoConfigSetup)
        (configSetup, Some(NoPreImport), Some(AutoConfig))
      case bspConfigSteps.ScalaCliSetup =>
        val configSetup = BspSetupProvider.getBspConfigSetup(workspace, ScalaCliSetup).getOrElse(NoConfigSetup)
        (configSetup, Some(NoPreImport), Some(AutoConfig))
    }

  /**
   * Computes configuration for BSP connection file regeneration.
   * Unlike [[getBuilderConfigurationParameters]], it always generates configuration,
   * ignoring any existing connection files.
   */
  def getBspConfigurationForRegeneration(
    jdk: Sdk,
    workspace: Path,
    configSetup: ConfigSetup
  ): (BspConfigSetup, Option[PreImportConfig]) =
    computeConfigurationTuple(jdk, workspace, configSetup).take(2)

  def workspaceSetupChoices(workspace: Path): List[ConfigSetup] = {
    val vfile = LocalFileSystem.getInstance().findFileByNioFile(workspace)

    val sbtChoice = if (SbtProjectImportProvider.canImport(vfile)) {
      val sbtVersion = detectSbtVersion(workspace, SbtUtil.defaultLauncherPath)
      if (sbtVersion >= SbtVersion("1.4")) {
        // sbt >= 1.4 : user choose: bloop or sbt
        if (ApplicationManager.getApplication.isUnitTestMode) List(SbtSetup)
        else List(SbtSetup, BloopSbtSetup)
      } else {
        List(BloopSbtSetup)
      }
    } else Nil

    val millChoice =
      if (BspSetupProvider.canImport(workspace, MillSetup)) List(MillSetup)
      else Nil

    val scalaCliChoice =
      if (BspSetupProvider.canImport(workspace, ScalaCliSetup)) List(ScalaCliSetup)
      else Nil

    val bloopChoice =
      if (BspUtil.bloopConfigDir(workspace).isDefined) List(BloopSetup)
      else Nil

    (sbtChoice ++ millChoice ++ scalaCliChoice ++ bloopChoice).distinct
  }
}

class BspSetupConfigStep(wizardContext: WizardContext, builder: BspProjectImportBuilder)
  extends ModuleWizardStep {

  private var runSetupTask: BspConfigSetup = NoConfigSetup

  /** Connection files and setup choices of one workspace, computed on first use. */
  private class WorkspaceSetup(val path: Path) {
    lazy val bspConfigs: List[(Path, BspConnectionDetails)] = BspConnectionConfig.workspaceBspConfigs(path)
    lazy val setupChoices: List[ConfigSetup] = {
      lazy val toolChoices = workspaceSetupChoices(path)
      if (bspConfigs.size == 1) List(NoSetup)
      else if (toolChoices.nonEmpty) toolChoices
      else List(NoSetup)
    }
  }

  private var currentSetup = new WorkspaceSetup(builder.workspace)

  /** Follows the builder's workspace, which the platform can change after creating this step. */
  private def workspaceSetup: WorkspaceSetup = {
    if (currentSetup.path != builder.workspace)
      currentSetup = new WorkspaceSetup(builder.workspace)
    currentSetup
  }

  private def setupTaskWorkspace: Path = workspaceSetup.path
  private def workspaceBspConfigs: List[(Path, BspConnectionDetails)] = workspaceSetup.bspConfigs
  private def configSetupChoices: List[ConfigSetup] = workspaceSetup.setupChoices

  private val existingJdk = BspJdkUtil.findOrCreateBestJdkForProject(Option(wizardContext.getProject), EelProviderUtil.getEelDescriptor(setupTaskWorkspace))

  private val bspSetupConfigStepUi = new BspSetupConfigStepUi(BspBundle.message("bsp.config.steps.setup.config.choose.tool"), configSetupChoices, existingJdk.isEmpty, Option(wizardContext.getProject))

  override def getComponent: JComponent = bspSetupConfigStepUi.mainComponent

  override def getPreferredFocusedComponent: JComponent = bspSetupConfigStepUi.chooseBspSetupList

  override def validate(): Boolean = {
    (workspaceBspConfigs.nonEmpty ||
      configSetupChoices.size == 1 ||
      bspSetupConfigStepUi.chooseBspSetupList.getSelectedIndex >= 0 ) &&
      bspSetupConfigStepUi.isJdkSelectedIfRequired
  }

  override def updateStep(): Unit = {
    bspSetupConfigStepUi.updateChooseBspSetupComponent(configSetupChoices)
  }

  override def updateDataModel(): Unit = {

    val configIndex =
      if (configSetupChoices.size == 1) 0
      else bspSetupConfigStepUi.chooseBspSetupList.getSelectedIndex

    val jdkOpt = if (configSetupChoices.size > configIndex && configIndex >= 0) {
      existingJdk.orElse(bspSetupConfigStepUi.getSelectedJdkIfRequired)
    } else None

    runSetupTask = jdkOpt match {
      case Some(jdk) => configureBuilder(jdk, builder, setupTaskWorkspace, configSetupChoices(configIndex))
      case _ => NoConfigSetup
    }

  }

  override def isStepVisible: Boolean = {
    builder.preImportConfig == AutoPreImport &&
      (configSetupChoices.size > 1 || existingJdk.isEmpty) &&
      workspaceBspConfigs.isEmpty
  }

  override def onWizardFinished(): Unit = {
    // TODO this spawns an indicator window which is not nice.
    // show a live log in the window or something?
    if (wizardContext.getProjectBuilder.isInstanceOf[BspProjectImportBuilder]) {
      bspSetupConfigStepUi.getSelectedJdkIfRequired.foreach(SdkUtils.addJdkIfNotExists)
      updateDataModel() // without it runSetupTask is null
      builder.prepare(wizardContext)
      //this will use DefaultProject, which will lead to exception IDEA-289729
      //builder.ensureProjectIsDefined(wizardContext)

      val willGenerateConfig = runSetupTask != NoConfigSetup
      builder.setBspConfigGenerated(willGenerateConfig)

      val task = new BspConfigSetupTask(runSetupTask)
      task.queue()
    }
  }

}
object BspSetupConfigStep {

  // When `BspConfigSetupTask` is changed to run in a non-blocking way, review
  // `BspOpenProjectProvider.shouldGenerateBspConfig`, because the logic implemented there
  // relies on the config setup running synchronously during project import via "New Project from Existing Sources".
  class BspConfigSetupTask(setup: BspConfigSetup)
    extends Task.Modal(null, BspBundle.message("bsp.config.steps.setup.config.task.title"), true) {

    override def run(indicator: ProgressIndicator): Unit = {
      val reporter = new IndicatorReporter(indicator)
      setup.run(indicator)(using reporter)
    }
  }
}

final class BspSetupConfigStepUi(
  @NlsContexts.Separator title: String,
  configSetups: Seq[ConfigSetup],
  showJdkComboBox: Boolean,
  project: Option[Project]
) {

  val mainComponent: JPanel = {
    val manager = new GridLayoutManager(5, 1)
    manager.setSameSizeHorizontally(false)
    new JPanel(manager)
  }
  private val chooseBspSetupModel = new DefaultListModel[String]
  val chooseBspSetupList = new JBList[String](chooseBspSetupModel)
  private val model = new ProjectSdksModel()

  val jdkComboBox: JdkComboBox = {
    model.reset(project.orNull)
    val jdkFilter: Condition[SdkTypeId] = (sdk: SdkTypeId) => sdk == JavaSdk.getInstance()
    new JdkComboBox(project.orNull, model, jdkFilter, null, jdkFilter, null)
  }

  locally {
    var row = 0
    val titleWithTip = withTooltip(new TitledSeparator(title), BspBundle.message("bsp.config.steps.setup.config.choose.tool.tooltip"))
    chooseBspSetupList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION)
    row = addTitledComponent(mainComponent, titleWithTip, chooseBspSetupList, row, shouldAddSpacer = false)

    if (showJdkComboBox) {
      val panelForComboBox = new JPanel(new GridBagLayout)
      val label = new JLabel("JDK")
      panelForComboBox.add(label, new GridBagConstraints(0, 1, 1, 1, 0, 0.0, GridBagConstraints.NORTHWEST, GridBagConstraints.NONE, JBUI.insetsTop(8), 0, 0))
      panelForComboBox.add(jdkComboBox, new GridBagConstraints(1, 1, 1, 1, 1.0, 0, GridBagConstraints.NORTHWEST, GridBagConstraints.HORIZONTAL, JBUI.insets(2, 10, 10, 0), 0, 0))
      val jdkTitleWithTip = withTooltip(new TitledSeparator(BspBundle.message("bsp.config.steps.setup.config.choose.jdk")), BspBundle.message("bsp.config.steps.setup.config.choose.jdk.tooltip"))
      addTitledComponent(mainComponent, jdkTitleWithTip, panelForComboBox, row, shouldAddSpacer = true)
    } else {
      addSpacer(mainComponent, row)
    }
  }

  def selectedConfigSetup: ConfigSetup =
    configSetups(chooseBspSetupList.getSelectedIndex)

  def updateChooseBspSetupComponent(configSetupChoices: Seq[ConfigSetup]): Unit = {
    val setupChoicesStrings = getConfigSetupChoicesStrings(configSetupChoices)
    chooseBspSetupModel.clear()
    setupChoicesStrings.foreach(chooseBspSetupModel.addElement)
    chooseBspSetupList.setSelectedIndex(0)
  }

  private def getConfigSetupChoicesStrings(configSetupChoices: Seq[ConfigSetup]): Seq[String] = {
    val recommendedSuffix = BspBundle.message("bsp.config.steps.choose.config.recommended.suffix")
    val configChoiceName = configSetupChoices.map(bspConfigSteps.configChoiceName)
    configChoiceName match {
      case Seq(head, tail@_*) =>
        s"$head ($recommendedSuffix)" +: tail
      case Nil =>
        Nil
    }
  }

  def getSelectedJdkIfRequired: Option[Sdk] =
    if (showJdkComboBox) Option(jdkComboBox.getSelectedJdk)
    else None


  def isJdkSelectedIfRequired: Boolean =
    if (showJdkComboBox) jdkComboBox.getSelectedJdk != null
    else true
}

class BspChooseConfigStep(builder: BspProjectImportBuilder)
  extends ModuleWizardStep {

  private val myComponent = {
    val manager = new GridLayoutManager(5, 1)
    manager.setSameSizeHorizontally(false)
    new JPanel(manager)
  }
  private val chooseBspConfig = new JBList[String]()
  private val chooseBspSetupModel = new DefaultListModel[String]
  chooseBspConfig.setSelectionMode(ListSelectionModel.SINGLE_SELECTION)
  chooseBspConfig.setModel(chooseBspSetupModel)

  /** Entries shown in the list; the selected index always refers to this list. */
  private var choices: List[(String, ServerChoice)] = Nil

  /** The entry chosen in [[updateDataModel]]. */
  private var chosen: Option[ServerChoice] = None

  {
    val chooseSetupTitle = new TitledSeparator(BspBundle.message("bsp.config.steps.choose.config.title"))
    val titleWithTip = withTooltip(chooseSetupTitle, BspBundle.message("bsp.config.steps.choose.config.title.tooltip"))
    addTitledComponent(myComponent, titleWithTip, chooseBspConfig, 0, shouldAddSpacer = true)
  }

  override def getComponent: JComponent = myComponent

  override def validate(): Boolean = {
    // config already chosen in previous step
    val alreadySet = builder.serverConfig != AutoConfig

    // there should be at least one config at this point
    val configsExist = !chooseBspConfig.isEmpty
    val configSelected = chooseBspConfig.getItemsCount == 1 || chooseBspConfig.getSelectedIndex >= 0

    alreadySet || (configsExist && configSelected)
  }

  override def updateStep(): Unit = {
    choices = serverChoices(builder.workspace, BspConnectionConfig.allBspConfigs(builder.workspace))
    chooseBspSetupModel.clear()
    choices.map(_._1).foreach(chooseBspSetupModel.addElement)
  }

  override def updateDataModel(): Unit = {
    val configIndex =
      if (chooseBspConfig.getItemsCount == 1) 0
      else chooseBspConfig.getSelectedIndex

    if (configIndex >= 0) {
      val (_, choice) = choices(configIndex)
      chosen = Some(choice)
      applyChoice(choice)
    }
  }

  override def onWizardFinished(): Unit = {
    // `BspSetupConfigStep.onWizardFinished` runs first and resets the pre-import task, so apply the choice again
    chosen.foreach(applyChoice)
    updateStep()
    if (builder.serverConfig == AutoConfig && chooseBspConfig.getItemsCount == 1) {
      val (_, choice) = choices.head
      applyChoice(choice)
    }
  }

  private def applyChoice(choice: ServerChoice): Unit = {
    builder.setServerConfig(choice.serverConfig)
    choice.preImportConfig.foreach(builder.setPreImportConfig)
  }

  override def isStepVisible: Boolean = {
    updateStep()
    builder.serverConfig == AutoConfig && chooseBspConfig.getItemsCount > 1
  }

  private[importing] def items: Seq[String] =
    (0 until chooseBspSetupModel.size()).map(chooseBspSetupModel.get)

  private[importing] def select(index: Int): Unit =
    chooseBspConfig.setSelectedIndex(index)
}
