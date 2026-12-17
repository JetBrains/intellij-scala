package org.jetbrains.plugins.scala.compiler

import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.actionSystem.{ActionManager, ActionUiKind, AnActionEvent}
import com.intellij.openapi.externalSystem.service.project.manage.{SourceFolderManager, SourceFolderManagerImpl}
import com.intellij.openapi.module.{Module, ModuleManager}
import com.intellij.openapi.roots.{ModuleRootManager, SourceFolder}
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.pom.java.LanguageLevel
import com.intellij.testFramework.{CompilerTester, EdtTestUtil, PlatformTestUtil}
import org.jetbrains.jps.model.java.JavaModuleSourceRootTypes
import org.jetbrains.plugins.scala.CompilationTests_IDEA
import org.jetbrains.plugins.scala.compiler.CompilerMessagesUtil.assertNoErrorsOrWarnings
import org.jetbrains.plugins.scala.compiler.data.IncrementalityType
import org.jetbrains.plugins.scala.compiler.testUtils.CompileServerTestUtil
import org.jetbrains.plugins.scala.extensions.inWriteAction
import org.jetbrains.plugins.scala.project.settings.ScalaCompilerConfiguration
import org.jetbrains.plugins.scala.util.TestUtils
import org.jetbrains.sbt.project.SbtExternalSystemImportingTestLike
import org.jetbrains.sbt.project.ScalaExternalSystemImportingTestBase.TestProjectCopyOptions
import org.junit.Assert.{assertEquals, assertFalse, assertNotNull, assertTrue}
import org.junit.Test
import org.junit.experimental.categories.Category
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

import java.nio.file.{Files, Path}
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

/**
 * Covers SCL-19660. In an sbt project with `sbt-buildinfo`, the generated folder `src_managed/main` was listed twice as a source folder.
 * Then the IDEA incremental compiler failed with "BuildInfo is already defined as case class BuildInfo".
 *
 * The test follows the steps from IJPL-159810: the project reloads while the generated folder is missing, and then
 * real sbt creates it again through `Scala.Sbt.GenerateManagedSources`. It checks two things:
 *  - The build with the IDEA incremental compiler has no errors (the workaround in SCL-8988).
 *  - The source folder is still listed twice. This check fails when the platform fixes IJPL-159810.
 */
@RunWith(classOf[JUnit4])
@Category(Array(classOf[CompilationTests_IDEA]))
class DuplicatedGeneratedSourceRootsTest extends SbtExternalSystemImportingTestLike {

  /** The Scala version of the test project. */
  private val ScalaVersion = "3.7.1"

  /** The folder for generated sources of the test project, relative to the project folder. */
  private val ManagedSourcesRelativePath = s"target/scala-$ScalaVersion/src_managed/main"

  /** The end of the URL of the generated source folder that the sbt import adds to the module. */
  private val ManagedSourcesUrlSuffix = s"/$ManagedSourcesRelativePath"

  /** How long to wait for sbt and for the IDE to update the project model. */
  private val WaitTimeoutSeconds = 300

  /** How long the source folder manager must stay without new updates before the test reads the project model. */
  private val QuietPeriod = 1.second

  override protected def getTestDataProjectPath: String =
    s"${TestUtils.getTestDataPath}/../../compiler-integration/testData/duplicatedGeneratedSourceRoots"

  override protected def getTestProjectCopyOptions: TestProjectCopyOptions =
    super.getTestProjectCopyOptions.copy(copyToTemporaryDir = true)

  override protected def projectJdkLanguageLevel: LanguageLevel = LanguageLevel.JDK_21

  // The test data downloads the sbt-buildinfo plugin.
  override protected def overrideBuildRepositories: Boolean = true

  override def setUp(): Unit = {
    super.setUp()
    CompileServerTestUtil.registerLongRunningThreads()
  }

  override protected def setupBeforeProjectImport(): Unit = {
    super.setupBeforeProjectImport()
    // As in the original reproduction, the project sync must not create `src_managed`. sbt creates it later.
    getCurrentExternalProjectSettings.generateManagedSourcesDuringProjectSync = false
  }

  @Test
  def compilationSucceedsWithDuplicatedGeneratedSourceRoot(): Unit = {
    // Reload the project. `src_managed` does not exist yet.
    importProject(false)
    assertFalse(s"$managedSourcesDir must not exist before sbt generates it", Files.exists(managedSourcesDir))

    // Run `managedSources` for the first time. The IDE adds the new folder as a source folder.
    generateManagedSources()
    assertEquals(
      s"One module must list the generated source folder once after the first generation.\n$sourceFoldersReport",
      Seq(1),
      managedSourceFolderCounts
    )

    // Delete `target` and reload the project while `src_managed` is missing. The reload keeps the old source folder,
    // but it cannot match it because its file is gone, so it registers the folder again. When sbt creates the folder,
    // the IDE adds a second source folder with the same URL.
    deleteTargetDirectory()
    importProject(false)
    assertFalse(s"$managedSourcesDir must not exist before sbt generates it again", Files.exists(managedSourcesDir))
    val countsAfterReload = managedSourceFolderCounts
    val reportAfterReload = sourceFoldersReport
    generateManagedSources()
    val countsAfterRegeneration = managedSourceFolderCounts

    assertTrue(s"The generated source folder is not in the project model.\n$sourceFoldersReport", managedSourceFolders.nonEmpty)
    // As in SCL-19660, both entries of the duplicate are marked generated.
    managedSourceFolders.foreach { folder =>
      assertTrue(s"Source folder ${folder.getUrl} must be marked as generated.\n$sourceFoldersReport", isGenerated(folder))
    }

    // The counts are read before the compilation, but checked after it. So the compilation is checked also when the
    // platform changes and these checks fail.
    assertCompilationWithIdeaIncrementalCompilerSucceeds()

    assertEquals(
      s"""After the reload, one module must list the generated source folder twice. If it is listed once,
         |IJPL-159810 is probably fixed: update this test to expect one source folder, keep the compilation check,
         |and close SCL-19660.
         |$sourceFoldersReport""".stripMargin,
      Seq(2),
      countsAfterRegeneration
    )
    assertEquals(
      s"""The reload must keep the old generated source folder in the model, once. If it does not, the platform changed
         |how it reloads a missing source folder, maybe as part of IJPL-159810. Check SCL-19660.
         |$reportAfterReload""".stripMargin,
      Seq(1),
      countsAfterReload
    )
  }

  private def projectDir: Path = Path.of(getProjectPath)

  private def managedSourcesDir: Path = projectDir.resolve(ManagedSourcesRelativePath)

  private def buildInfoFile: Path = managedSourcesDir.resolve("sbt-buildinfo/BuildInfo.scala")

  private def modules: Seq[Module] = ModuleManager.getInstance(getMyProject).getModules.toSeq

  private def sourceFolders(module: Module): Seq[SourceFolder] =
    ModuleRootManager.getInstance(module).getContentEntries.toSeq.flatMap(_.getSourceFolders.toSeq)

  /** For each module, its source folders that point to the generated `src_managed/main` folder. */
  private def managedSourceFoldersByModule: Map[Module, Seq[SourceFolder]] =
    modules.map(module => module -> sourceFolders(module).filter(_.getUrl.endsWith(ManagedSourcesUrlSuffix))).toMap

  /**
   * How many times each module lists the generated `src_managed/main` folder. Modules that do not list it are left out.
   * For example, `Seq(2)` means that one module lists the folder twice.
   */
  private def managedSourceFolderCounts: Seq[Int] =
    managedSourceFoldersByModule.values.map(_.size).filter(_ > 0).toSeq

  /** All source folders of all modules that point to the generated `src_managed/main` folder. */
  private def managedSourceFolders: Seq[SourceFolder] =
    managedSourceFoldersByModule.values.flatten.toSeq

  private def isGenerated(folder: SourceFolder): Boolean =
    Option(folder.getJpsElement.getProperties(JavaModuleSourceRootTypes.SOURCES)).exists(_.isForGeneratedSources)

  /** Lists the source folders of every module, to explain a failed assertion. */
  private def sourceFoldersReport: String =
    modules.map { module =>
      val folders = sourceFolders(module).map { folder =>
        val generated = if (isGenerated(folder)) " [generated]" else ""
        s"    ${folder.getUrl}$generated"
      }
      (s"  Module ${module.getName}:" +: folders).mkString("\n")
    }.mkString("Source folders:\n", "\n", "")

  /**
   * Runs sbt through the action `Scala.Sbt.GenerateManagedSources`, like `managedSources` in the sbt shell.
   * Then waits until the IDE adds the new source folders to the project model.
   */
  private def generateManagedSources(): Unit = {
    runGenerateManagedSourcesAction()
    // sbt runs again after `target` was deleted, so the file comes from this run.
    assertTrue(s"sbt did not generate $buildInfoFile", Files.exists(buildInfoFile))

    // Like "Reload All from Disk" in the original reproduction.
    refreshProjectDir()
    waitForSourceFolderManager()
  }

  /**
   * Runs the action `Scala.Sbt.GenerateManagedSources`. In unit test mode the platform runs its background task
   * synchronously, so sbt has finished when this method returns. The action reports its result only to the sync view,
   * which is a dummy in tests, so the caller checks the generated file instead.
   */
  private def runGenerateManagedSourcesAction(): Unit = {
    val action = ActionManager.getInstance().getAction("Scala.Sbt.GenerateManagedSources")
    assertNotNull("Could not find registered action with id 'Scala.Sbt.GenerateManagedSources'", action)
    val context = SimpleDataContext.getProjectContext(getMyProject)
    val event = AnActionEvent.createEvent(context, null, "fake-place-for-tests", ActionUiKind.NONE, null)
    action.actionPerformed(event)
  }

  private def deleteTargetDirectory(): Unit = {
    refreshProjectDir()
    val target = VfsUtil.findFile(projectDir.resolve("target"), true)
    assertNotNull("The target folder of the project does not exist", target)
    inWriteAction(target.delete(this))
    assertFalse("The target folder of the project was not deleted", Files.exists(projectDir.resolve("target")))
  }

  private def refreshProjectDir(): Unit = {
    val dir = VfsUtil.findFile(projectDir, true)
    VfsUtil.markDirtyAndRefresh(false, true, true, dir)
  }

  /**
   * The import gives [[SourceFolderManagerImpl]] the source folders that do not exist yet. The manager adds each one
   * to the project model when it appears on disk. This method waits until the manager adds the generated folder.
   */
  private def waitForSourceFolderManager(): Unit = {
    val manager = SourceFolderManager.getInstance(getMyProject).asInstanceOf[SourceFolderManagerImpl]

    def isWaitingForManagedSources: Boolean =
      modules.exists { module =>
        Option(manager.getSourceFolders(module.getName)).exists(_.asScala.exists(_.endsWith(ManagedSourcesUrlSuffix)))
      }

    PlatformTestUtil.waitWithEventsDispatching(
      s"The source folder manager did not add the generated source folder in time.\n$sourceFoldersReport",
      () => !isWaitingForManagedSources,
      WaitTimeoutSeconds
    )

    // The manager registers its model update a moment after the folder leaves its waiting list. So keep waiting for
    // updates until no new one appears for a while.
    var lastUpdateNanos = System.nanoTime()
    PlatformTestUtil.waitWithEventsDispatching(
      s"The source folder manager did not finish its updates in time.\n$sourceFoldersReport",
      () => {
        if (waitForSourceFolderManagerUpdates(manager)) lastUpdateNanos = System.nanoTime()
        System.nanoTime() - lastUpdateNanos > QuietPeriod.toNanos
      },
      WaitTimeoutSeconds
    )
  }

  /**
   * Waits until the model updates that [[SourceFolderManagerImpl]] started so far finish.
   *
   * @return `true` if there was at least one update
   */
  private def waitForSourceFolderManagerUpdates(manager: SourceFolderManagerImpl): Boolean = {
    var hadUpdates = false
    EdtTestUtil.runInEdtAndWait { () =>
      manager.consumeBulkOperationsState { future =>
        PlatformTestUtil.waitForFuture(future, WaitTimeoutSeconds * 1000L)
        hadUpdates = true
        kotlin.Unit.INSTANCE
      }
    }
    hadUpdates
  }

  private def assertCompilationWithIdeaIncrementalCompilerSucceeds(): Unit = {
    ScalaCompilerConfiguration.instanceIn(getMyProject).incrementalityType = IncrementalityType.IDEA
    val compiler = new CompilerTester(getMyProject, modules.asJava, null, false)
    val messages =
      try compiler.make().asScala.toSeq
      finally compiler.tearDown()
    assertNoErrorsOrWarnings(messages)
  }
}
