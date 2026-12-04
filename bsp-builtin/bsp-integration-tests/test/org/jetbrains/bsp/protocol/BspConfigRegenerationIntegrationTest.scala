package org.jetbrains.bsp.protocol

import com.google.gson.Gson
import com.intellij.execution.process.ProcessOutputType
import com.intellij.notification.{Notification, NotificationType}
import com.intellij.openapi.externalSystem.model.task.{ExternalSystemTaskId, ExternalSystemTaskNotificationListener, ExternalSystemTaskType}
import com.intellij.openapi.externalSystem.service.notification.ExternalSystemProgressNotificationManager
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.io.NioFiles
import org.jetbrains.bsp.settings.BspProjectSettings
import org.jetbrains.bsp.settings.BspProjectSettings.{AutoConfig, BspConfigFile, BspServerConfig}
import org.jetbrains.bsp.{BSP, BspBundle, BspProjectStructureImportingTestUtils, BspUtil, SbtOverBspExternalSystemImportingTestCase}
import org.jetbrains.plugins.scala.SlowTests2
import org.jetbrains.plugins.scala.extensions.PathExt
import org.jetbrains.plugins.scala.notifications.CollectingNotificationsListener
import org.jetbrains.plugins.scala.util.TestUtils
import org.jetbrains.sbt.project.ProjectStructureDsl.*
import org.jetbrains.sbt.project.ScalaExternalSystemImportingTestBase.TestProjectCopyOptions
import org.jetbrains.sbt.project.utils.ProjectStructureComparisonContext
import org.jetbrains.sbt.project.{ExactMatch, ProjectStructureAssertionsFixture, ProjectStructureMatcher}
import org.junit.Assert.{assertEquals, assertFalse, assertNotNull, assertTrue, fail}
import org.junit.experimental.categories.Category

import java.nio.file.{Files, Path, StandardOpenOption}
import java.util.concurrent.ConcurrentLinkedQueue
import scala.jdk.CollectionConverters.*

/**
 * Tests when sbt project import regenerates a BSP connection file and which recovery notifications it shows.
 * The startup failure tests use [[createCountingServer]] to control how the connection closes and count retries.
 * The `keep-running` marker lets the test close the connection while the Java process stays alive.
 *
 * @see [[BspConnectionFileNotificationService.showConfigChangedNotification]]
 */
@Category(Array(classOf[SlowTests2]))
class BspConfigRegenerationIntegrationTest extends SbtOverBspExternalSystemImportingTestCase
  with ProjectStructureMatcher
  with ExactMatch {

  override protected def getTestDataProjectPath: String =
    s"${TestUtils.getTestDataPath}/sbt/projects/simple"

  override protected def getTestProjectCopyOptions: TestProjectCopyOptions =
    super.getTestProjectCopyOptions.copy(copyToTemporaryDir = true)

  override protected def setupBeforeProjectImport(): Unit = {
    super.setupBeforeProjectImport()

    // The temporary copy can contain files left by tests that run sbt in the shared sample.
    Seq(".bsp", "target", "project/target").foreach { relativePath =>
      val directory = getTestProjectPath.resolve(relativePath)
      if (Files.exists(directory)) NioFiles.deleteRecursively(directory)
    }
  }

  // Each test sets up the connection files it needs before importing the project.
  override protected def generateSbtBspConfigurationFileIfNeeded(): Unit = ()

  protected lazy val projectStructureAssertions: ProjectStructureAssertionsFixture =
    new ProjectStructureAssertionsFixture(getMyProject)

  def test_whenConnectionFileMissing_shouldRegenerateWithAutoConfig(): Unit =
    runImportAndVerify()

  def test_whenConnectionFileMissing_andServerConfigPointsToNonexistentPath_shouldResetToAutoConfig(): Unit = {
    adjustProjectSettings { settings =>
      settings.serverConfig = BspConfigFile(getTestProjectPath / "temp")
    }

    runImportAndVerify(serverConfig = AutoConfig)
  }

  def test_whenConnectionFileMissing_andServerConfigPointsToExistingBspFile_shouldPreserveServerConfig(): Unit = {
    adjustProjectSettings { settings =>
      settings.serverConfig = BspConfigFile(getTestProjectPath.resolve(".bsp/sbt.json"))
    }

    runImportAndVerify(
      serverConfig = BspConfigFile(getTestProjectPath.resolve(".bsp/sbt.json")),
    )
  }

  // Verifies that regeneration before BSP server startup is not triggered
  // (it's confirmed by the assertion on the "config changed" notification content),
  // even though `BspProjectSettings.autoRegenerateBspConfigOnServerStartup` is enabled,
  // because this setting applies only to Scala CLI and Mill projects.
  def test_whenBrokenFile_andAutoRegenerateEnabled_shouldShowNotification(): Unit = {
    createBrokenConnectionFile(fileName = "sbt.json")

    adjustProjectSettings { settings =>
      settings.autoRegenerateBspConfigOnServerStartup = true
    }

    runImportAndVerify(
      configChangedNotification = true,
      autoRegenerate = true
    )
  }

  def test_whenBrokenFile_andConfigNotMarkedAsGenerated_shouldShowNotification(): Unit = {
    createBrokenConnectionFile(fileName = "sbt.json")

    adjustProjectSettings { settings =>
      settings.connectionFileHash = currentConnectionFileHash
    }

    runImportAndVerify(configChangedNotification = true)
  }

  def test_whenBrokenFile_andConnectionFileChangedExternally_shouldShowNotification(): Unit = {
    createBrokenConnectionFile(fileName = "sbt.json")

    adjustProjectSettings { settings =>
      settings.bspConfigGenerated = true
      settings.connectionFileHash = connectionFileHashDifferentFromCurrent
    }

    runImportAndVerify(
      configChangedNotification = true,
      bspConfigGenerated = true
    )
  }

  def test_whenBrokenFile_andConnectionFileNotChangedExternally_shouldNotShowNotification(): Unit = {
    createBrokenConnectionFile(fileName = "sbt.json")

    adjustProjectSettings { settings =>
      settings.bspConfigGenerated = true
      settings.connectionFileHash = currentConnectionFileHash
    }

    runImportAndVerify(
      bspConfigGenerated = true
    )
  }

  def test_whenMultipleBrokenFiles_andConfigNotMarkedAsGenerated_shouldShowNotificationAndAdjustServerConfig(): Unit = {
    createBrokenConnectionFile(fileName = "other.json")
    createBrokenConnectionFile(fileName = "sbt.json")

    adjustProjectSettings { settings =>
      settings.connectionFileHash = currentConnectionFileHash
    }

    runImportAndVerify(
      configChangedNotification = true,
      serverConfig = BspConfigFile(getTestProjectPath.resolve(".bsp/sbt.json"))
    )
  }

  def test_whenMultipleBrokenFiles_andConnectionFileChangedExternally_shouldShowNotificationAndAdjustServerConfig(): Unit = {
    createBrokenConnectionFile(fileName = "other.json")
    createBrokenConnectionFile(fileName = "sbt.json")

    adjustProjectSettings { settings =>
      settings.bspConfigGenerated = true
      settings.connectionFileHash = connectionFileHashDifferentFromCurrent
    }

    runImportAndVerify(
      configChangedNotification = true,
      bspConfigGenerated = true,
      serverConfig = BspConfigFile(getTestProjectPath.resolve(".bsp/sbt.json"))
    )
  }

  def test_whenMultipleBrokenFiles_andConnectionFileNotChangedExternally_shouldAdjustServerConfigAndNotShowNotification(): Unit = {
    createBrokenConnectionFile(fileName = "other.json")
    createBrokenConnectionFile(fileName = "sbt.json")

    adjustProjectSettings { settings =>
      settings.bspConfigGenerated = true
      settings.connectionFileHash = currentConnectionFileHash
    }

    runImportAndVerify(
      bspConfigGenerated = true,
      serverConfig = BspConfigFile(getTestProjectPath.resolve(".bsp/sbt.json"))
    )
  }

  // Regeneration adds sbt.json beside the old file. The next startup must select sbt.json.
  def test_whenServerExitsBeforeInitialization_shouldRegenerateAndShowNotification(): Unit = {
    createConnectionFileOfExitingServer(serverName = "other")

    adjustProjectSettings { settings =>
      settings.connectionFileHash = currentConnectionFileHash
    }

    runImportAndVerify(
      configChangedNotification = true,
      serverConfig = BspConfigFile(getTestProjectPath.resolve(".bsp/sbt.json"))
    )
  }

  def test_whenValidFile_andBuildCannotBeLoaded_shouldFailWithoutChangingFile(): Unit = {
    generateSbtBspConfigurationFile(getTestProjectPath)
    val buildError = "Cannot load this build: missing required BSP test setting"
    // A syntax error can leave sbt reading its retry prompt from the BSP input stream.
    Files.writeString(getTestProjectPath.resolve("build.sbt"),
      s"""
         |Global / onLoad := { _ =>
         |  System.err.println("$buildError")
         |  sys.exit(1)
         |}
         |""".stripMargin, StandardOpenOption.APPEND)

    val savedHash = connectionFileHashDifferentFromCurrent
    adjustProjectSettings(_.connectionFileHash = savedHash)
    val output = assertImportFailsWithoutChangingFile(getTestProjectPath.resolve(".bsp/sbt.json"))
    assertTrue(output, output.contains(buildError))
    assertFalse(output, output.contains(BspBundle.message("bsp.protocol.server.failed")))
    val settings = BspUtil.getBspProjectSettings(getMyProject, getTestProjectPath).get
    assertEquals("Failed startup must preserve the last working hash", Int.box(savedHash), settings.connectionFileHash)
  }

  /**
   * Uses `keep-running` to close the connection before initialization while the server process stays alive.
   * The import must report a closed connection, leave the connection file alone, and skip regeneration and retry.
   */
  def testClosedConnectionWithLiveProcessSkipsRegeneration(): Unit = {
    val connectionFile = createCountingServer()
    Files.createFile(getTestProjectPath.resolve("keep-running"))
    assertImportFailsWithoutChangingFile(connectionFile,
      expectedError = BspBundle.message("bsp.protocol.connection.closed.before.initialization")
    )
    assertEquals(1, Files.readAllLines(getTestProjectPath.resolve("server-starts")).size())
    assertFalse(Files.exists(getTestProjectPath.resolve(".bsp/sbt.json")))
  }

  def testFailedRegenerationKeepsTheStartupErrorAndOffersManualRecovery(): Unit = {
    val connectionFile = createCountingServer()
    Files.writeString(getTestProjectPath.resolve("build.sbt"), "lazy val broken = ")
    val output = assertImportFailsWithoutChangingFile(connectionFile, expectedNotifications = Seq(ManualRecoveryId))
    assertTrue(output, output.contains(BspBundle.message("bsp.protocol.server.failed")))
    assertEquals(1, Files.readAllLines(getTestProjectPath.resolve("server-starts")).size())
  }

  /**
   * The sbt repair task succeeds but leaves the connection file unchanged. The retry launches
   * the same Java test server, which exits before answering initialization again. The import
   * must stop after that retry.
   */
  def testSuccessfulRegenerationFollowedByAnotherEarlyExitStopsAfterOneRetry(): Unit = {
    val connectionFile = createCountingServer()
    // Record a successful repair without changing the server command.
    Files.writeString(getTestProjectPath.resolve("build.sbt"),
      """
        |bspConfig := IO.append(baseDirectory.value / "installer-runs", "repair\n")
        |""".stripMargin, StandardOpenOption.APPEND)

    val output = assertImportFailsWithoutChangingFile(connectionFile)
    assertEquals(1, Files.readAllLines(getTestProjectPath.resolve("installer-runs")).size())
    assertEquals(2, Files.readAllLines(getTestProjectPath.resolve("server-starts")).size())
    assertTrue(output, output.contains("server exited on launch 2"))
  }

  def testReplacedConnectionFileIsLeftAloneAfterEarlyExit(): Unit = {
    val connectionFile = createCountingServer()
    val replacement = Files.readString(connectionFile).replace("original-server", "replacement-server")
    Files.writeString(getTestProjectPath.resolve("replacement.json"), replacement)
    assertImportFailsWithoutChangingFile(connectionFile, expectedContents = Some(replacement))
    assertEquals(1, Files.readAllLines(getTestProjectPath.resolve("server-starts")).size())
  }

  /**
   * Writes a Java stand-in and returns the `.bsp/other.json` file that tells the IDE how to launch it.
   * Each launch appends one line to `server-starts`, so the tests can count launch attempts.
   *
   * If the workspace contains `keep-running`, the program closes stdout before sending any BSP reply
   * and stays alive until the IDE closes its input. Otherwise, it exits before sending a reply.
   * If `replacement.json` exists, the program copies it over the active connection file before exiting.
   */
  private def createCountingServer(): Path = {
    val workspace = getTestProjectPath
    val source = workspace.resolve("ExitingServer.java")
    Files.writeString(source,
      """import java.nio.file.*;
        |class ExitingServer {
        |  public static void main(String[] args) throws Exception {
        |    Files.writeString(Path.of("server-starts"), "start\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        |    System.err.println("server exited on launch " + Files.readAllLines(Path.of("server-starts")).size());
        |    if (Files.exists(Path.of("keep-running"))) {
        |      System.out.close();
        |      // Keep the process alive until the IDE closes the other end of stdin.
        |      System.in.transferTo(java.io.OutputStream.nullOutputStream());
        |    }
        |    Path replacement = Path.of("replacement.json");
        |    if (Files.exists(replacement)) {
        |      Files.copy(replacement, Path.of(args[0]), StandardCopyOption.REPLACE_EXISTING);
        |    }
        |  }
        |}
        |""".stripMargin)
    val file = workspace.resolve(".bsp/other.json")
    Files.createDirectories(file.getParent)
    val javaExecutable = Path.of(System.getProperty("java.home"), "bin", "java").toString
    val argv = new Gson().toJson(Seq(javaExecutable, source.toString, file.toString).asJava)
    Files.writeString(file, s"""{"name":"original-server","version":"1","bspVersion":"2.1.0","languages":["scala"],"argv":$argv}""")
    file
  }

  private val ManualRecoveryId = "bsp.regenerate.connection.file"
  private val ConfigChangedId = "bsp.configuration.file.changed"

  /**
   * Checks the startup error, final file contents and recovery notifications, and returns the import's build output.
   */
  private def assertImportFailsWithoutChangingFile(
    connectionFile: Path,
    expectedContents: Option[String] = None,
    expectedNotifications: Seq[String] = Seq.empty,
    expectedError: String = BspBundle.message("bsp.protocol.bsp.server.exited.before.initialization")
  ): String = {
    val connectionFileContent = expectedContents.getOrElse(Files.readString(connectionFile))
    val notificationsCollector = CollectingNotificationsListener.subscribeOnAllTypes(getMyProject)
    val output = new ConcurrentLinkedQueue[String]
    val listener = new ExternalSystemTaskNotificationListener {
      override def onTaskOutput(id: ExternalSystemTaskId, text: String, outputType: ProcessOutputType): Unit = {
        if (id.getProjectSystemId == BSP.ProjectSystemId && id.getType == ExternalSystemTaskType.RESOLVE_PROJECT && id.findProject() == getMyProject)
          output.add(text)
      }
    }
    val subscription = Disposer.newDisposable()
    try {
      ExternalSystemProgressNotificationManager.getInstance().addNotificationListener(listener, subscription)
      expectedImportFailure = true
      importProject(false)
    } finally {
      Disposer.dispose(subscription)
    }

    assertTrue(
      s"Expected the import to fail with '$expectedError', but got: $importFailure",
      importFailure.exists(_.contains(expectedError))
    )
    assertEquals("The connection file should not be changed", connectionFileContent, Files.readString(connectionFile))

    val connectionFileNotifications = notificationsCollector.getNotifications.map(_.getDisplayId)
      .filter(id => id == ConfigChangedId || id == ManualRecoveryId)
    assertEquals("Unexpected BSP connection file notifications", expectedNotifications, connectionFileNotifications)
    output.asScala.mkString
  }

  /** When `true`, a failed import is saved in [[importFailure]] and does not fail the test. */
  private var expectedImportFailure = false

  /** The error message and details of the failed import, when [[expectedImportFailure]] is set. */
  private var importFailure: Option[String] = None

  override protected def handleImportFailure(errorMessage: String, errorDetails: String): Unit =
    if expectedImportFailure then
      importFailure = Some(s"$errorMessage\n$errorDetails")
    else
      super.handleImportFailure(errorMessage, errorDetails)

  private def currentConnectionFileHash: Int =
    BspConnectionConfig.workspaceBspConfigsHash(getTestProjectPath)

  /**
   * By setting the connection file hash to a different value from the current hash,
   * we simulate a situation where the connection file was modified externally between BSP
   * server startups. In such a case, the connection file hash stored in the settings differs from the hash
   * calculated before the server starts, and it's used to decide whether the "config changed" notification should be displayed.
   *
   * @see [[org.jetbrains.bsp.protocol.BspConfigRegeneration.runGeneration]]
   */
  private def connectionFileHashDifferentFromCurrent: Int =
    ~currentConnectionFileHash

  private def adjustProjectSettings(configurator: BspProjectSettings => Unit): Unit =
    configurator(getCurrentExternalProjectSettings)

  /**
   * Creates a BSP connection file with valid JSON structure but an empty `argv`,
   * causing the BSP server startup to fail. This simulates a situation where the BSP connection file
   * contains invalid data e.g., points to a non-existent JDK.
   */
  private def createBrokenConnectionFile(fileName: String): Unit = {
    val file = getTestProjectPath.resolve(".bsp").resolve(fileName)
    Files.createDirectories(file.getParent)
    Files.writeString(file, """{"name":"sbt","version":"1.12.12","bspVersion":"2.1.0-M1","languages":["scala"],"argv":[]}""")
  }

  /** Uses `java -version` as a server that exits before it can answer `build/initialize`. */
  private def createConnectionFileOfExitingServer(serverName: String): Path = {
    val java = Path.of(System.getProperty("java.home"), "bin", "java").toString.replace('\\', '/')
    val file = getTestProjectPath.resolve(".bsp").resolve(s"$serverName.json")
    Files.createDirectories(file.getParent)
    Files.writeString(file, s"""{"name":"$serverName","version":"1.0.0","bspVersion":"2.1.0-M1","languages":["scala"],"argv":["$java","-version"]}""")
    file
  }

  /**
   * Asserts that a "config changed" notification with the server startup failure reason was shown.
   *
   * @see [[BspConnectionFileNotificationService.showConfigChangedNotification]].
   */
  private def assertConfigChangedNotificationShown(notifications: Seq[Notification]): Unit = {
    val configNotifications = notifications.filter { notification =>
      notification.getTitle == BspBundle.message("bsp.protocol.config.file.regenerated") &&
        notification.getGroupId == BSP.NotificationGroup.getDisplayId

    }
    if configNotifications.isEmpty then
      fail("Expected config changed notification, but none was shown")

    val notification = configNotifications.last
    val expectedContent = "regenerated because the BSP server failed to start"
    assertTrue(
      s"Expected notification content to contain '$expectedContent', but got: ${notification.getContent}",
      notification.getContent.contains(expectedContent)
    )
  }

  /**
   * Imports the project and verifies the outcome:
   *  - the current project structure matches the expected one
   *  - if `configChangedNotification` is `true`, a "config changed" notification was shown
   *  - no unexpected warning/error notifications were emitted
   *  - BSP project settings match the expected values after regeneration.
   */
  private def runImportAndVerify(
    configChangedNotification: Boolean = false,
    serverConfig: BspServerConfig = AutoConfig,
    bspConfigGenerated: Boolean = false,
    autoRegenerate: Boolean = false
  ): Unit = {
    val notificationsCollector = CollectingNotificationsListener.subscribeOnAllTypes(getMyProject)

    importProject(false)
    assertSimpleProjectStructure()

    val notifications = notificationsCollector.getNotifications

    if configChangedNotification then
      assertConfigChangedNotificationShown(notifications)

    val expectedEmptyNotifications =
      if configChangedNotification then
        notifications.filter { n =>
          n.getType == NotificationType.WARNING || n.getType == NotificationType.ERROR
        }
      else
        notifications

    projectStructureAssertions.assertNoNotificationsShown(expectedEmptyNotifications)

    val settings = BspUtil.getBspProjectSettings(getMyProject, getTestProjectPath).orNull
    assertNotNull("BspProjectSettings should not be null", settings)
    assertNotNull("connectionFileHash should not be null", settings.connectionFileHash)
    assertEquals("Unexpected serverConfig", serverConfig, settings.serverConfig)
    assertEquals("Unexpected bspConfigGenerated", bspConfigGenerated, settings.bspConfigGenerated)
    assertEquals("Unexpected autoRegenerateBspConfigOnServerStartup", autoRegenerate, settings.autoRegenerateBspConfigOnServerStartup)
  }

  private def assertSimpleProjectStructure(): Unit = {
    val scalaLibraries = BspProjectStructureImportingTestUtils.expectedScalaLibraryWithScalaSdk("2.13.14", useScalaSdkExtraClasspath = true)

    val expectedProject = new project("simple") {
      libraries := scalaLibraries
      libraries.inexactMatch()

      modules := Seq(
        new module("simple") {
          contentRoots := Seq(getProjectPath)
          libraryDependencies := BspProjectStructureImportingTestUtils.expectedLibraryDependencies(scalaLibraries, "simple")
          sources := Seq("src/main/scala", "src/main/java")
          testSources := Seq("src/test/scala", "src/test/java")
          resources := Seq("src/main/resources")
          testResources := Seq("src/test/resources")
          excluded := Seq("target", ".bloop", ".bsp")
        },
        new module("simple-build") {
          contentRoots := Seq(s"$getProjectPath/project")
          sources := Nil
          testSources := Nil
          resources := Nil
          testResources := Nil
          excluded := Nil
        }
      )
    }

    given ProjectStructureComparisonContext = ProjectStructureComparisonContext.Implicit.default(using getMyProject)
    assertProjectsEqual(expectedProject, getMyProject)
  }
}
