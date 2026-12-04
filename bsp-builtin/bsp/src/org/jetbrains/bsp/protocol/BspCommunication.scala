package org.jetbrains.bsp.protocol

import com.google.gson.Gson
import com.intellij.concurrency.SensitiveProgressWrapper
import com.intellij.openapi.Disposable
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.externalSystem.importing.ImportSpecBuilder
import com.intellij.openapi.externalSystem.util.ExternalSystemUtil
import com.intellij.openapi.progress.{EmptyProgressIndicator, ProgressIndicator, ProgressManager}
import com.intellij.openapi.project.{Project, ProjectUtil}
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.provider.EelProviderUtil
import org.jetbrains.annotations.TestOnly
import org.jetbrains.bsp.*
import org.jetbrains.bsp.project.BspExternalSystemManager
import org.jetbrains.bsp.project.importing.BspProjectOpenProcessor.isScalaCliOrMill
import org.jetbrains.bsp.protocol.BspCommunication.*
import org.jetbrains.bsp.protocol.BspConfigRegeneration.RegenerationReason
import org.jetbrains.bsp.protocol.BspNotifications.BspNotification
import org.jetbrains.bsp.protocol.session.*
import org.jetbrains.bsp.protocol.session.BspServerConnector.*
import org.jetbrains.bsp.protocol.session.BspSession.*
import org.jetbrains.bsp.protocol.session.jobs.BspSessionJob
import org.jetbrains.bsp.settings.BspProjectSettings.BspServerConfig
import org.jetbrains.bsp.settings.{BspExecutionSettings, BspProjectSettings}
import org.jetbrains.plugins.scala.build.BuildReporter
import org.jetbrains.plugins.scala.extensions.PathExt
import org.jetbrains.plugins.scala.extensions.executionContext.appExecutionContext
import org.jetbrains.plugins.scala.isUnitTestMode

import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import scala.concurrent.{Future, Promise}
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.{Failure, Success, Try}

class BspCommunication private[protocol](base: Path, initialServerConfig: BspServerConfig) extends Disposable {

  private val log = Logger.getInstance(classOf[BspCommunication])

  /** Owns the session and shares one startup between overlapping requests. [[openSession]] does the startup itself. */
  private val slot = new SharedSessionSlot

  /** Tracks process cleanup after a failed startup or an explicit session close. */
  private[bsp] def lastSessionTermination: Future[Unit] = slot.lastSessionTermination

  private[protocol] var connectionFileHash = BspConnectionConfig.workspaceBspConfigsHash(base)

  lazy val exitCommands: List[List[String]] = {
    val workspace = base.toCanonicalPath
    val files = BspConnectionConfig.workspaceBspConfigs(workspace)
    val argvExitCommands = files.flatMap { file =>
      val bspConnectionDetails = BspExternalSystemManager.parseAsMap(file._1)
      bspConnectionDetails.get(argvExit).flatMap{comand =>
        Try {comand.asInstanceOf[java.util.List[String]]}.toOption.map(_.asScala.toList)
      }
    }
    argvExitCommands
  }

  /** Queues the job once the session is ready unless the caller cancels or stops the session. */
  private def acquireSessionAndSubmit[T, A](
    job: BspSessionJob[T, A],
    canGenerateBspConfigFile: Boolean,
    indicator: ProgressIndicator
  )(using BuildReporter): Future[(T, A)] =
    slot.acquireAndSubmit(indicator)(openSession(job, canGenerateBspConfigFile, _)) {
      case Success(session) =>
        session.run(job).future
      case Failure(error: BspError) =>
        // Fail the job so its future includes the BSP messages received during startup.
        job.cancelWithError(error)
        job.future
      case Failure(error) =>
        Future.failed(error)
    }

  /** Starts a session and retries once if regenerating the connection file succeeds. */
  private def openSession(
    job: BspSessionJob[?,?],
    canGenerateBspConfigFile: Boolean,
    startupIndicator: slot.StartupProgressIndicator
  )(using reporter: BuildReporter): Either[BspError, BspSession] = {
    if (startupIndicator.isCanceled) return Left(BspTaskCancelled)

    given EelDescriptor = EelProviderUtil.getEelDescriptor(base)
    val project = findProject
    given ctx: SessionContext = SessionContext(
      project,
      bspProjectSettings = project.flatMap(BspUtil.getBspProjectSettings(_, base)),
      indicator = startupIndicator,
      initialServerConfig
    )

    val regeneration = regenerateBeforeStartup(canGenerateBspConfigFile)
    val (startedSession, regenerationAfterStart) = startAndRepair(job, startupIndicator, regeneration)

    startedSession match {
      // Cancel or Stop during repair leaves the original startup error. The callers receive BspTaskCancelled,
      // so do not report a connection failure or offer to regenerate the file.
      case Left(_) if startupIndicator.isCanceled =>
        Left(BspTaskCancelled)
      case Left(error) =>
        val procLogMsg = BspBundle.message("bsp.protocol.connection.failed", error.getMessage)
        job.log(procLogMsg)
        log.warn("BSP connection failed", error)

        if (canRegenerationHelp(error, regenerationAfterStart)) {
          findProject.foreach { project =>
            val service = BspConnectionFileNotificationService.getInstance(project)
            service.showRegenerateBspConnectionFileNotification(base)
          }
        }

        Left(error)
      case Right(newSession) =>
        storeConnectionFileHash
        Right(newSession)
    }
  }

  /** Stores the launched session in the startup indicator so [[closeSession]] can stop it during the handshake. */
  private def startSession(
    job: BspSessionJob[?, ?],
    startupIndicator: slot.StartupProgressIndicator
  )(using ctx: SessionContext, reporter: BuildReporter, eelDescriptor: EelDescriptor): Either[BspError, BspSession] =
    if (startupIndicator.isCanceled) Left(BspTaskCancelled)
    else prepareSession.flatMap { sessionBuilder =>
      val newSession = sessionBuilder
        .withInitialJob(jobs.startupJob(job))
        .addNotificationCallback(projectCallback)
        .withTraceLogPredicate(() => BspExecutionSettings.executionSettingsFor(base).traceBsp)
        .create
      startupIndicator.publish(newSession)
      val initialized =
        if (startupIndicator.isCanceled) Left(BspTaskCancelled)
        else newSession.awaitInitialization(Some(ctx.indicator))

      initialized match {
        case Right(_) =>
          Right(newSession)
        case Left(error) =>
          startupIndicator.discard(error)
          Left(error)
      }
    }

  /**
   * Regenerates the connection file before the start if the project settings ask for it
   * (see [[shouldRegenerateBeforeStartup]]).
   *
   * @return what the startup can still do with the file if the start fails.
   */
  private def regenerateBeforeStartup(
    canGenerateBspConfigFile: Boolean
  )(using SessionContext, BuildReporter, EelDescriptor): Regeneration = {
    if (!canGenerateBspConfigFile) return Regeneration.NotAllowed
    if (!shouldRegenerateBeforeStartup) return Regeneration.Available

    if (regenerateAndStoreHash(RegenerationReason.BeforeServerStartup)) Regeneration.Done
    else Regeneration.Available
  }

  /**
   * Starts the session. If the start fails with an error that a new connection file can fix,
   * and `regeneration` is `Available`, regenerates the file and starts once more.
   *
   * @return the start result and the new regeneration state: `Done` after a successful
   *         regeneration, `NotAllowed` after a failed one, else unchanged.
   *         [[openSession]] uses the state to decide whether to offer the "regenerate" notification.
   */
  private def startAndRepair(
    job: BspSessionJob[?, ?],
    startupIndicator: slot.StartupProgressIndicator,
    regeneration: Regeneration
  )(using ctx: SessionContext, reporter: BuildReporter, eelDescriptor: EelDescriptor): (Either[BspError, BspSession], Regeneration) =
    startSession(job, startupIndicator) match {
      case Left(error) if regeneration == Regeneration.Available && !ctx.indicator.isCanceled && canRegenerationHelp(error, regeneration) =>
        log.warn("BSP server failed to start, attempting to regenerate connection file", error)
        if (regenerateAndStoreHash(RegenerationReason.ServerFailure)) (startSession(job, startupIndicator), Regeneration.Done)
        else (Left(error), Regeneration.NotAllowed)
      case started =>
        (started, regeneration)
    }

  /** Regenerates the connection file and remembers its new hash. Returns whether the regeneration succeeded. */
  private def regenerateAndStoreHash(reason: RegenerationReason)(using SessionContext, BuildReporter, EelDescriptor): Boolean = {
    val newHash = regenerateConnectionFile(reason)
    newHash.foreach(connectionFileHash = _)
    newHash.isDefined
  }

  private[protocol] def regenerateConnectionFile(
    reason: RegenerationReason
  )(using SessionContext, BuildReporter, EelDescriptor): Option[Int] =
    BspConfigRegeneration.regenerateBspConfig(base, reason)

  /**
   * Returns whether regenerating the connection file could fix the startup error.
   * An invalid configuration always qualifies. An early server exit qualifies only if the file was not
   * regenerated in this startup (`regeneration` is not `Done`) and the server was launched from the selected file.
   */
  private def canRegenerationHelp(error: BspError, regeneration: Regeneration)(using SessionContext): Boolean = error match {
    case _: BspConnectionConfigError => true
    case exit: BspServerExitedError => regeneration != Regeneration.Done && launchedWithSelectedFile(exit)
    case _ => false
  }

  /**
   * Returns whether the server was launched from the selected connection file, with the same path and contents it has now.
   * Only then can regenerating that file fix the early exit.
   * Returns `false` for sbt, because a broken `build.sbt` also stops sbt early when its connection file is valid.
   */
  private def launchedWithSelectedFile(error: BspServerExitedError)(using SessionContext): Boolean =
    error.launchedWith.exists(method => !GenericConnector.isSbtServer(method.details) && serverConnectionDetails.contains(method))

  /**
   * Reads the selected connection file (see [[BspConnectionConfig.selectedConnectionFile]]) again, because it can change
   * during the startup. Returns `None` if no file is selected or the file cannot be read.
   */
  private def serverConnectionDetails(using ctx: SessionContext): Option[ProcessBsp] = {
    val selectedFile = BspConnectionConfig.selectedConnectionFile(ctx.serverConfig, BspConnectionConfig.workspaceConfigurationFiles(base))
    selectedFile.flatMap { path =>
      BspConnectionConfig.readConnectionFile(path)(using new Gson).toOption.map(ProcessBsp(path, _))
    }
  }

  private def storeConnectionFileHash(using ctx: SessionContext): Unit =
    ctx.bspProjectSettings.foreach { settings =>
      val currentHash = BspConnectionConfig.workspaceBspConfigsHash(base)
      settings.connectionFileHash = currentHash
    }

  /** Chooses the connector for the configured server and launches the server. */
  private[protocol] def prepareSession(using ctx: SessionContext, reporter: BuildReporter, eelDescriptor: EelDescriptor): Either[BspError, Builder] = {
    val connector = BspServerConnector.forConfig(base, ctx.serverConfig, ctx.project)
    connector.flatMap(_.connect(using reporter, Some(ctx.indicator)))
  }

  /**
   * Checks whether the BSP connection file should be regenerated before the server starts.
   * Returns `false` for freshly imported projects (where `connectionFileHash` is null) to avoid overwriting the initial connection file.
   * Only applicable to Scala CLI and Mill projects.
   */
  private def shouldRegenerateBeforeStartup(using ctx: SessionContext): Boolean = {
    val isSettingEnabled =
      ctx.bspProjectSettings.exists { settings =>
        settings.autoRegenerateBspConfigOnServerStartup && settings.connectionFileHash != null

      }
    isSettingEnabled && isScalaCliOrMill(base)
  }

  private def findProject: Option[Project] =
    for {
      vfsPath <- Option(VfsUtil.findFile(base, false))
      project <- Option(ProjectUtil.guessProjectForFile(vfsPath))
    } yield project

  private val projectCallback: NotificationCallback = {
    case BspNotifications.DidChangeBuildTarget(didChange) =>
      for {
        project <- findProject
        _ <- BspUtil.getBspProjectSettings(project, base)
      } {
        if isUnitTestMode then
          projectCallbackInvocationCount.incrementAndGet()

        log.info("[BspCommunication] Got DidChangeBuildTarget notification. Project refresh is triggered")
        ExternalSystemUtil.refreshProjects(new ImportSpecBuilder(project, BSP.ProjectSystemId))
      }
    case _ => // ignore
  }

  /** Number of times [[projectCallback]] has triggered a reload. */
  @TestOnly
  private[protocol] val projectCallbackInvocationCount = new AtomicInteger(0)
  
  /** Stops the published session and startup requests submitted before this close. */
  private[bsp] def closeSession(): Future[Unit] =
    slot.close()

  private[protocol] def isIdle(now: Long, timeout: Duration): Boolean =
    slot.current.exists(s => s.isAlive && now - s.getLastActivity > timeout.toMillis)

  def alive: Boolean =
    slot.current.exists(_.isAlive)

  /**
   * Push a notification into the BSP session as if the BSP server had sent it.
   *
   * This is done to simplify the tests and avoid depending on a specific BSP server implementation whether
   * it sends particular notifications after certain actions or not. The goal in tests is to verify that a given notification
   * triggers the expected actions in IntelliJ.
   */
  @TestOnly
  private[protocol] def simulateServerNotificationForTest(notification: BspNotification): Unit =
    slot.current match {
      case Some(s) => s.notifications(notification)
      case None    => throw new IllegalStateException(s"No live BSP session for workspace $base")
    }

  /**
   * Returns a job while a background thread starts or reuses the session.
   * Cancelling the job cancels its own startup indicator.
   *
   * @param canGenerateBspConfigFile allows the job to regenerate the connection file when it has a parent indicator
   */
  def run[T, A](task: BspSessionTask[T],
                default: A,
                aggregator: NotificationAggregator[A],
                processLogger: ProcessLogger,
                canGenerateBspConfigFile: Boolean
               )
               (implicit reporter: BuildReporter): BspJob[(T, A)] = {
    val job = jobs.create(task, default, aggregator, processLogger)

    val progressManager = ProgressManager.getInstance()
    val parentIndicator = Option(progressManager.getProgressIndicator)
    val indicator = parentIndicator.map(new SensitiveProgressWrapper(_)).getOrElse(new EmptyProgressIndicator())
    val result = Promise[(T, A)]()
    val allowRegeneration = canGenerateBspConfigFile && parentIndicator.isDefined
    acquireSessionAndSubmit(job, allowRegeneration, indicator).onComplete(result.tryComplete)

    new BspJob[(T, A)] {
      override def future: Future[(T, A)] = result.future

      override def cancel(): Unit = {
        indicator.cancel()
        job.cancel()
        result.tryFailure(BspTaskCancelled)
      }
    }
  }

  def run[T](bspSessionTask: BspSessionTask[T],
             notifications: NotificationCallback,
             processLogger: ProcessLogger)
            (implicit reporter: BuildReporter): BspJob[T] = {
    val callback = (_: Unit, n: BspNotification) => notifications(n)
    val job = run(bspSessionTask, (), callback, processLogger, canGenerateBspConfigFile = false)
    new NonAggregatingBspJob(job)
  }

  override def dispose(): Unit = slot.dispose()
}

object BspCommunication {

  /** Tells whether one session startup can still regenerate the connection file, or already did it. */
  private enum Regeneration {
    /** No regeneration succeeded yet. If the start fails, the startup can regenerate the file once and start again. */
    case Available
    /** The startup cannot regenerate the file: the caller does not allow it, or the regeneration after a failed start failed. */
    case NotAllowed
    /** The file was regenerated in this startup. It is not regenerated again, and an early server exit is not blamed on it. */
    case Done
  }

  private[protocol] case class SessionContext(
    project: Option[Project],
    bspProjectSettings: Option[BspProjectSettings],
    indicator: ProgressIndicator,
    initialServerConfig: BspServerConfig
  ) {
    def serverConfig: BspServerConfig =
      bspProjectSettings.map(_.serverConfig).getOrElse(initialServerConfig)
  }

  val argvExit = "argvExit"

  def forWorkspace(baseDir: Path, config: BspServerConfig): BspCommunication = {
    if (!baseDir.isDirectory)
      throw new IllegalArgumentException(s"Base path for BspCommunication is not a directory: $baseDir")
    else
      BspCommunicationService.getInstance.communicate(baseDir, config)
  }

  def forWorkspace(baseDir: Path, project: Project): BspCommunication = {
    val bspSettings = BspUtil.getBspProjectSettings(project, baseDir).getOrElse {
      throw IllegalArgumentException(s"No BSP project is linked at $baseDir in project '${project.getName}'")
    }
    forWorkspace(baseDir, bspSettings.serverConfig)
  }
}
