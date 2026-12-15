package org.jetbrains.bsp.project.importing

import com.intellij.ide.util.newProjectWizard.AddModuleWizard
import com.intellij.ide.util.projectWizard.{ModuleWizardStep, WizardContext}
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.externalSystem.importing.ImportSpecBuilder
import com.intellij.openapi.externalSystem.service.execution.ProgressExecutionMode
import com.intellij.openapi.externalSystem.util.{ExternalSystemApiUtil, ExternalSystemUtil}
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.{IdeaTestUtil, JavaModuleTestCase, PlatformTestUtil, VfsTestUtil}
import org.jetbrains.bsp.project.BspUnlinkedProjectAware
import org.jetbrains.bsp.project.importing.bspConfigSteps.{MillSetup, ServerChoice}
import org.jetbrains.bsp.project.importing.setup.NoConfigSetup
import org.jetbrains.bsp.settings.BspProjectSettings
import org.jetbrains.bsp.settings.PreImportConfig.{BloopSbtPreImport, NoPreImport}
import org.jetbrains.bsp.settings.BspProjectSettings.{BloopConfig, BspConfigFile, BspServerConfig}
import org.jetbrains.bsp.{BSP, BspUtil}
import org.junit.Assert.{assertEquals, assertFalse, assertNotNull, assertTrue}

import java.nio.file.Path
import javax.swing.JPanel
import scala.collection.mutable
import scala.jdk.CollectionConverters.*

/** Choosing one of several BSP connection files during import and Open/Link. */
class BspConnectionFileChoiceTest extends JavaModuleTestCase {

  private val connectionJson =
    """{"name": "%s", "version": "1.0", "bspVersion": "2.1.0", "languages": ["scala"], "argv": ["%s"]}"""

  override def setUp(): Unit = {
    super.setUp()
    // Without a registered JDK the wizard does not configure the builder at all
    val jdk = IdeaTestUtil.getMockJdk17
    WriteAction.runAndWait(() => ProjectJdkTable.getInstance.addJdk(jdk, getTestRootDisposable))
  }

  private def workspaceDir: VirtualFile = {
    val baseDir = PlatformTestUtil.getOrCreateProjectBaseDir(myProject)
    assertNotNull(baseDir)
    baseDir
  }

  private def workspace: Path = workspaceDir.toNioPath

  private def createConnectionFile(fileName: String, dir: VirtualFile = workspaceDir): Path = {
    val content = connectionJson.format(fileName.stripSuffix(".json"), "server")
    VfsTestUtil.createFile(dir, s".bsp/$fileName", content).toNioPath
  }

  private def chooseInWizard(label: String): BspProjectImportBuilder = {
    val builder = new BspProjectImportBuilder
    val context = new WizardContext(null, getTestRootDisposable)
    context.setProjectFileDirectory(workspace, false)
    context.setProjectBuilder(builder)
    val steps = new BspProjectImportProvider(builder).createSteps(context).toSeq
    finishWizard(builder, steps, label)
  }

  /**
   * Runs the wizard of Project Structure > Modules > + > Import Module for `moduleDir`. The real platform wizard is used,
   * because it creates the steps for the host project's directory and sets `moduleDir` only afterwards.
   */
  private def importModuleInWizard(moduleDir: VirtualFile, fileName: String): BspProjectImportBuilder = {
    val builder = new BspProjectImportBuilder
    // A dialog parent selects the Project Structure variant of the wizard
    val wizard = new AddModuleWizard(getProject, new JPanel(), moduleDir.getPath, new BspProjectImportProvider(builder))
    Disposer.register(getTestRootDisposable, wizard.getDisposable)
    finishWizard(builder, wizard.getSequence.getAllSteps.asScala.toSeq, fileName)
  }

  /**
   * Selects the entry whose label contains `label` (a file name, or Bloop) in the connection file chooser
   * and finishes the wizard like the platform does.
   */
  private def finishWizard(
    builder: BspProjectImportBuilder,
    steps: Seq[ModuleWizardStep],
    label: String
  ): BspProjectImportBuilder = {
    val chooser = steps.collectFirst { case s: BspChooseConfigStep => s }.get
    assertTrue("The connection file chooser must be shown", chooser.isStepVisible)
    // `allBspConfigs` also lists system-level connection files, so select by label
    val index = chooser.items.indexWhere(_.contains(label))
    assertTrue(s"$label must be listed in ${chooser.items}", index >= 0)
    chooser.select(index)
    chooser.updateDataModel()
    steps.foreach(_.onWizardFinished())
    builder
  }

  def testWizardKeepsChosenConnectionFile(): Unit = {
    createConnectionFile("a.json")
    val custom = createConnectionFile("custom.json")

    val builder = chooseInWizard("custom.json")

    assertEquals(BspConfigFile(custom), builder.serverConfig)
  }

  def testWizardShowsConnectionFileChooserForBloopWorkspace(): Unit = {
    VfsTestUtil.createDir(workspaceDir, ".bloop")
    createConnectionFile("a.json")
    val custom = createConnectionFile("custom.json")

    val builder = chooseInWizard("custom.json")

    assertEquals(BspConfigFile(custom), builder.serverConfig)
  }

  def testWizardOffersBloopNextToConnectionFiles(): Unit = {
    VfsTestUtil.createDir(workspaceDir, ".bloop")
    createConnectionFile("a.json")
    createConnectionFile("custom.json")

    val builder = chooseInWizard("Bloop")

    assertEquals(BloopConfig, builder.serverConfig)
    assertEquals(NoPreImport, builder.preImportConfig)
  }

  def testWizardOffersSbtWithBloopForOldSbt(): Unit = {
    // sbt older than 1.4 has no BSP server of its own, so only Bloop through sbt is a setup choice
    VfsTestUtil.createFile(workspaceDir, "build.sbt")
    VfsTestUtil.createFile(workspaceDir, "project/build.properties", "sbt.version=1.3.13")
    createConnectionFile("a.json")
    createConnectionFile("custom.json")

    val builder = chooseInWizard("sbt with Bloop")

    assertEquals(BloopConfig, builder.serverConfig)
    assertEquals("The Bloop export must survive the setup step finishing first", BloopSbtPreImport, builder.preImportConfig)
  }

  def testImportModuleUsesModuleConnectionFilesWhenHostHasSeveral(): Unit = {
    createConnectionFile("a.json")
    createConnectionFile("host.json")
    val moduleDir = getTempDir.createVirtualDir()
    createConnectionFile("a.json", moduleDir)
    val custom = createConnectionFile("custom.json", moduleDir)

    val builder = importModuleInWizard(moduleDir, "custom.json")

    assertEquals(BspConfigFile(custom), builder.serverConfig)
  }

  def testImportModuleUsesModuleConnectionFilesWhenHostHasOne(): Unit = {
    createConnectionFile("host.json")
    val moduleDir = getTempDir.createVirtualDir()
    createConnectionFile("a.json", moduleDir)
    val custom = createConnectionFile("custom.json", moduleDir)

    val builder = importModuleInWizard(moduleDir, "custom.json")

    assertEquals(BspConfigFile(custom), builder.serverConfig)
  }

  def testExistingConnectionFilesAreNotRegeneratedForMill(): Unit = {
    VfsTestUtil.createFile(workspaceDir, "build.mill")
    createConnectionFile("mill-bsp.json")
    createConnectionFile("custom.json")

    val params = bspConfigSteps.getBuilderConfigurationParameters(IdeaTestUtil.getMockJdk17, workspace, MillSetup)

    assertEquals(NoConfigSetup, params.bspConfigSetup)
    assertEquals("The server config chosen by the user must be kept", None, params.serverConfig)
  }

  /** Links the workspace like [[BspOpenProjectProvider.doLinkProject]] does before its deferred callback. */
  private def linkWorkspace(): BspProjectSettings = {
    val settings = new BspProjectSettings()
    settings.setExternalProjectPath(workspace.toString)
    BspUtil.bspSettings(getProject).linkProject(settings)
    settings
  }

  /**
   * Runs the Open/Link setup with a fake chooser that picks the entry whose label contains `choice`
   * (`None` means Cancel). Returns the entries of every prompt, and the server config the full refresh saw
   * (`None` if it did not run).
   */
  private def linkAndRecord(
    settings: BspProjectSettings,
    choice: Option[String]
  ): (Seq[List[ServerChoice]], Option[BspServerConfig]) = {
    val prompts = mutable.Buffer.empty[List[ServerChoice]]
    var configSeenByRefresh: Option[BspServerConfig] = None
    val choose: List[(String, ServerChoice)] => Option[ServerChoice] = { entries =>
      prompts += entries.map(_._2)
      choice.flatMap(label => entries.find(_._1.contains(label))).map(_._2)
    }
    new BspOpenProjectProvider().configureAndRefreshAfterLink(
      getProject,
      workspace,
      settings,
      choose,
      () => configSeenByRefresh = Some(settings.serverConfig)
    )
    (prompts.toSeq, configSeenByRefresh)
  }

  def testOpenOrLinkAsksForConnectionFileBeforeRefresh(): Unit = {
    val a = createConnectionFile("a.json")
    val custom = createConnectionFile("custom.json")

    val (prompts, configSeenByRefresh) = linkAndRecord(linkWorkspace(), Some("custom.json"))

    assertEquals(
      "Without a .bloop directory only the files are offered",
      Seq(Set(BspConfigFile(a), BspConfigFile(custom))),
      prompts.map(_.map(_.serverConfig).toSet)
    )
    assertEquals(Some(BspConfigFile(custom)), configSeenByRefresh)
  }

  def testOpenOrLinkOffersBloopNextToConnectionFiles(): Unit = {
    VfsTestUtil.createDir(workspaceDir, ".bloop")
    createConnectionFile("a.json")
    createConnectionFile("custom.json")
    val settings = linkWorkspace()

    val (prompts, configSeenByRefresh) = linkAndRecord(settings, Some("Bloop"))

    assertTrue(s"Bloop must be offered in $prompts", prompts.head.contains(ServerChoice(BloopConfig, Some(NoPreImport))))
    assertEquals(Some(BloopConfig), configSeenByRefresh)
    assertEquals(NoPreImport, settings.preImportConfig)
  }

  def testOpenOrLinkUnlinksProjectOnCancel(): Unit = {
    createConnectionFile("a.json")
    createConnectionFile("custom.json")

    val (prompts, configSeenByRefresh) = linkAndRecord(linkWorkspace(), choice = None)

    assertEquals(1, prompts.size)
    assertEquals("The full refresh must not run after Cancel", None, configSeenByRefresh)
    assertFalse(
      "After Cancel the project must be unlinked, so that the IDE can offer to link it again",
      new BspUnlinkedProjectAware().isLinkedProject(getProject, workspace.toString)
    )
    // Linking again must work; it throws `AlreadyImportedProjectException` if the old link is still there
    linkWorkspace()
  }

  def testOpenOrLinkRemovesPreviewModuleOnCancel(): Unit = {
    createConnectionFile("a.json")
    createConnectionFile("custom.json")
    val settings = linkWorkspace()
    // The preview refresh of `doLinkProject` creates a module before the dialog is shown
    ExternalSystemUtil.refreshProject(
      workspace.toString,
      new ImportSpecBuilder(getProject, BSP.ProjectSystemId).usePreviewMode().use(ProgressExecutionMode.MODAL_SYNC)
    )
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    def bspModules = ModuleManager.getInstance(getProject).getModules.filter(ExternalSystemApiUtil.isExternalSystemAwareModule(BSP.ProjectSystemId, _))
    assertFalse("The preview refresh must create a BSP module", bspModules.isEmpty)

    linkAndRecord(settings, choice = None)
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()

    assertEquals("After Cancel the preview module must be removed", Seq.empty, bspModules.map(_.getName).toSeq)
  }

  def testOpenOrLinkDoesNotAskAgainAfterWizardChoice(): Unit = {
    createConnectionFile("a.json")
    val custom = createConnectionFile("custom.json")
    val settings = linkWorkspace()
    settings.serverConfig = BspConfigFile(custom)

    val (prompts, configSeenByRefresh) = linkAndRecord(settings, Some("a.json"))

    assertEquals(Seq.empty, prompts)
    assertEquals(Some(BspConfigFile(custom)), configSeenByRefresh)
  }
}
