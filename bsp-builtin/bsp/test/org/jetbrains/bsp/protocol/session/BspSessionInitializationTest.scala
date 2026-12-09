package org.jetbrains.bsp.protocol.session

import ch.epfl.scala.bsp4j.{BuildClientCapabilities, InitializeBuildParams}
import com.intellij.openapi.progress.{EmptyProgressIndicator, ProgressManager}
import com.intellij.openapi.util.io.NioFiles
import com.intellij.platform.eel.EelDescriptor
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import org.jetbrains.bsp.protocol.{BspCommunication, BspJob, BspNotifications}
import org.jetbrains.bsp.protocol.BspCommunication.SessionContext
import org.jetbrains.bsp.protocol.BspConfigRegeneration.RegenerationReason
import org.jetbrains.bsp.settings.BspProjectSettings.AutoConfig
import org.jetbrains.plugins.scala.build.{BuildReporter, NoOpBuildReporter}
import org.jetbrains.plugins.scala.extensions.executionContext.appExecutionContext
import org.jetbrains.bsp.protocol.session.GenericConnector.RemoteProcessPid
import org.jetbrains.bsp.{BspBundle, BspConnectionError, BspConnectionFileError, BspServerExitedError, BspTaskCancelled}
import org.junit.Assert.{assertEquals, assertFalse, assertSame, assertTrue, fail}

import java.io.{IOException, OutputStream}
import java.nio.file.{Files, Path}
import java.util.concurrent.{CompletableFuture, ConcurrentLinkedQueue, TimeUnit}
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger}
import scala.concurrent.{Await, Future, Promise}
import scala.concurrent.duration.*
import scala.util.Using

/**
 * Checks what happens to a BSP session and its jobs when startup succeeds, fails, or is cancelled.
 * Most tests use [[TestBspServer]] to choose when the server replies or disconnects.
 * The process-exit tests launch Java so the session can observe whether the process is still alive.
 */
class BspSessionInitializationTest extends BasePlatformTestCase {

  private val server = new TestBspServer

  /** The lines that the session passed to the logger of its first job. */
  private val processLog = new ConcurrentLinkedQueue[String]

  private val initializeParams = new InitializeBuildParams(
    "test client", "1.0", "2.0", "file:///workspace/", new BuildClientCapabilities(java.util.List.of("scala"))
  )

  private given BuildReporter = new NoOpBuildReporter {}

  private val starts = new AtomicInteger
  private val cleanups = new AtomicInteger
  private val builder = server.sessionBuilder(initializeParams, () => {
    cleanups.incrementAndGet()
    ()
  })
  private var createdSession: Option[BspSession] = None

  /** Uses the test pipes for each launch and counts how often startup requests a server. */
  private def communicationFor(workspace: Path): BspCommunication = new BspCommunication(workspace, AutoConfig) {
    override private[protocol] def prepareSession(using SessionContext, BuildReporter, EelDescriptor) = {
      if (starts.incrementAndGet() == 1) Right(builder)
      else Left(BspConnectionError("No more test servers"))
    }
  }

  /** Owns the workspace and closes its communication before deleting the files. */
  private def withCommunication(create: Path => BspCommunication)(test: BspCommunication => Unit): Unit = {
    val workspace = Files.createTempDirectory("bsp-session")
    given Using.Releasable[BspCommunication] = communication => {
      server.close()
      communication.dispose()
      Await.ready(communication.lastSessionTermination, 5.seconds)
      ()
    }
    try {
      Using.resource(create(workspace))(test)
    } finally {
      NioFiles.deleteRecursively(workspace)
    }
  }

  /** Submits a job that can complete as soon as its session is ready. */
  private def submit(communication: BspCommunication): BspJob[Unit] =
    communication.run[Unit]((_, _) => CompletableFuture.completedFuture(()), _ => (), _ => ())

  /** Starts a session with a job that records the server's output until teardown. */
  private def startSession(sessionBuilder: BspSession.Builder = builder): BspSession = {
    val job = jobs.create[Unit, Unit]((_, _) => CompletableFuture.completedFuture(()), (), (_, _) => (), processLog.add)
    val result = sessionBuilder.withInitialJob(job).create
    createdSession = Some(result)
    result
  }

  override def tearDown(): Unit =
    try {
      server.close()
      createdSession.foreach(session => Await.ready(session.shutdown(), 5.seconds))
    } finally {
      super.tearDown()
    }

  def testConnectionClosesBeforeReplyWithoutProcess(): Unit = {
    val starting = startSession()
    server.readInitializeRequestId()
    server.close()

    val closed = BspConnectionError(BspBundle.message("bsp.protocol.connection.closed.before.initialization"))
    assertEquals(Left(closed), Await.result(Future(starting.awaitInitialization(None)), 5.seconds))
  }

  def testProcessExitedBeforeFirstWriteLogsItsErrorOutput(): Unit = {
    val java = Path.of(System.getProperty("java.home"), "bin", "java")
    val process = new ProcessBuilder(java.toString, "-version").start()
    try {
      assertTrue(process.waitFor(5, TimeUnit.SECONDS))
      val processBuilder = BspSession.builder(RemoteProcessPid, process.getInputStream, process.getErrorStream,
        process.getOutputStream, initializeParams, cleanup = () => (), serverProcess = Some(process))
      val starting = startSession(processBuilder)
      Await.result(Future(starting.awaitInitialization(None)), 5.seconds) match {
        case Left(_: BspServerExitedError) => assertFalse("Expected java -version output on stderr", processLog.isEmpty)
        case other => fail(s"Expected a confirmed process exit, got $other")
      }
    } finally {
      process.destroyForcibly().waitFor()
    }
  }

  def testInitializeWriteFailureWhileProcessIsAliveKeepsConnectionError(): Unit = {
    val workspace = Files.createTempDirectory("bsp-write-failure")
    try {
      val source = workspace.resolve("WaitingServer.java")
      Files.writeString(source,
        """class WaitingServer {
          |  public static void main(String[] args) throws Exception {
          |    System.in.transferTo(java.io.OutputStream.nullOutputStream());
          |  }
          |}""".stripMargin)
      val java = Path.of(System.getProperty("java.home"), "bin", "java")
      val process = new ProcessBuilder(java.toString, source.toString).start()
      try {
        // Fail the client write while the process still has its stdin open.
        val brokenOutput = new OutputStream {
          override def write(b: Int): Unit = throw new IOException("test initialize write failed")
        }
        val processBuilder = BspSession.builder(RemoteProcessPid, process.getInputStream, process.getErrorStream,
          brokenOutput, initializeParams, cleanup = () => (), serverProcess = Some(process))
        val starting = startSession(processBuilder)
        Await.result(Future(starting.awaitInitialization(None)), 5.seconds) match {
          case Left(error: BspConnectionError) => assertTrue(error.getMessage, error.getMessage.contains("test initialize write failed"))
          case other => fail(s"Expected the original write failure, got $other")
        }
        assertTrue(process.isAlive)
      } finally {
        process.destroyForcibly().waitFor()
      }
    } finally {
      NioFiles.deleteRecursively(workspace)
    }
  }

  def testServerAnswersAndThenExits_SessionIsInitialized(): Unit = {
    val starting = startSession()
    val requestId = server.readInitializeRequestId()
    server.replyInitialized(requestId)
    server.close()

    Await.result(Future(starting.awaitInitialization(None)), 5.seconds) match {
      case Right(result) => assertEquals("test server", result.getDisplayName)
      case Left(error) => fail(s"Expected an initialized session, but got: $error")
    }
  }

  def testCancellingJobDuringInitializationStopsStartup(): Unit = {
    withCommunication(communicationFor) { communication =>
      val taskRan = new AtomicBoolean(false)
      val job = communication.run[Unit]((_, _) => {
        taskRan.set(true)
        CompletableFuture.completedFuture(())
      }, _ => (), _ => ())
      server.readInitializeRequestId()
      job.cancel()

      assertEquals(BspTaskCancelled, Await.result(job.future.failed, 5.seconds))
      // Shutdown sends the next request only after the initialization wait ends.
      server.answerShutdown()
      assertFalse(taskRan.get())
    }
  }

  def testConcurrentShutdownReturnsSharedFutureDuringJobCancellation(): Unit = {
    val cancelling = Promise[Unit]()
    val resume = Promise[Unit]()
    val job = new Bsp4jJob[Unit, Unit]((_, _) => CompletableFuture.completedFuture(()), (), (_, _) => (), _ => ()) {
      override def cancel(): Unit = {
        cancelling.trySuccess(())
        Await.result(resume.future, 10.seconds)
        super.cancel()
      }
    }
    val session = builder.withInitialJob(job).create
    createdSession = Some(session)
    server.readInitializeRequestId()

    val first = Future(session.shutdown())
    val shared = try {
      Await.result(cancelling.future, 5.seconds)
      Await.result(Future(session.shutdown()), 5.seconds)
    } finally {
      resume.trySuccess(())
    }
    assertSame(shared, Await.result(first, 5.seconds))
    server.answerShutdown()
    Await.result(shared, 5.seconds)
    assertEquals(1, cleanups.get())
  }

  def testOverlappingJobsShareHandshakeFailureAndLaterJobStartsAgain(): Unit = {
    withCommunication(communicationFor) { communication =>
      val first = submit(communication)
      val requestId = server.readInitializeRequestId()
      val waiting = submit(communication)
      val cancelled = submit(communication)
      cancelled.cancel()
      assertEquals(BspTaskCancelled, Await.result(cancelled.future.failed, 5.seconds))

      server.failInitialization(requestId, "startup failed")
      val error = startupError(first)
      assertTrue(error.isInstanceOf[BspConnectionError])
      assertTrue(error.getMessage.contains("startup failed"))
      assertSame(error, startupError(waiting))
      assertEquals(1, starts.get())
      server.answerShutdown()
      Await.result(communication.lastSessionTermination, 5.seconds)

      assertEquals(BspConnectionError("No more test servers"), startupError(submit(communication)))
      assertEquals(2, starts.get())
    }
  }

  def testCancellingFirstJobLeavesStartupRunningForWaitingJob(): Unit = {
    withCommunication(communicationFor) { communication =>
      def submit(value: Int) = communication.run[Int]((_, _) => CompletableFuture.completedFuture(value), _ => (), _ => ())
      val first = submit(1)
      val requestId = server.readInitializeRequestId()
      val waiting = submit(2)
      first.cancel()
      assertEquals(BspTaskCancelled, Await.result(first.future.failed, 5.seconds))
      server.replyInitialized(requestId)
      assertEquals(2, Await.result(waiting.future, 5.seconds))
      assertEquals(3, Await.result(submit(3).future, 5.seconds))
      assertEquals(1, starts.get())

      assertEquals("build/initialized", server.readMethod())
      val shutdown = communication.closeSession()
      server.answerShutdown()
      Await.result(shutdown, 5.seconds)
    }
  }

  def testStopCancelsBothPendingJobsAndShutsTheServerDownOnce(): Unit = {
    withCommunication(communicationFor) { communication =>
      val first = submit(communication)
      server.readInitializeRequestId()
      val waiting = submit(communication)
      val shutdown = communication.closeSession()

      assertEquals(BspTaskCancelled, Await.result(first.future.failed, 5.seconds))
      assertEquals(BspTaskCancelled, Await.result(waiting.future.failed, 5.seconds))
      assertEquals(1, starts.get())
      server.answerShutdown()
      Await.result(shutdown, 5.seconds)
      assertEquals(1, cleanups.get())
      assertEquals("build/exit", server.readMethod())
      assertTrue("The session should close stdin after build/exit", server.isInputAtEnd)
    }
  }

  /**
   * A stopped BSP startup can finish in the background after a new job requests a session.
   * The old attempt must leave the new startup registered so later jobs can join it.
   */
  def testStoppedAttemptFinishingAfterNewRequestPreservesItsStartup(): Unit = {
    val preparing = Promise[Unit]()
    val finishPreparation = Promise[Unit]()
    val replacementPreparing = Promise[Unit]()
    val finishReplacement = Promise[Unit]()
    val replacementError = BspConnectionError("replacement server failed to start")

    def create(workspace: Path): BspCommunication = new BspCommunication(workspace, AutoConfig) {
      override private[protocol] def prepareSession(using SessionContext, BuildReporter, EelDescriptor) = {
        if (starts.incrementAndGet() == 1) {
          preparing.success(())
          Await.result(finishPreparation.future, 10.seconds)
          Left(BspTaskCancelled)
        } else {
          replacementPreparing.trySuccess(())
          Await.result(finishReplacement.future, 10.seconds)
          Left(replacementError)
        }
      }
    }

    withCommunication(create) { communication =>
      try {
        val original = submit(communication)
        Await.result(preparing.future, 5.seconds)
        Await.result(communication.closeSession(), 5.seconds)
        assertEquals(BspTaskCancelled, Await.result(original.future.failed, 5.seconds))

        val replacement = submit(communication)
        finishPreparation.success(())
        Await.result(replacementPreparing.future, 5.seconds)
        val follower = submit(communication)
        finishReplacement.success(())

        assertSame(replacementError, startupError(replacement))
        assertSame(replacementError, startupError(follower))
        assertEquals(2, starts.get())
      } finally {
        finishPreparation.trySuccess(())
        finishReplacement.trySuccess(())
      }
    }
  }

  def testStopDuringRepairEndsStartupWithoutReportingConnectionFailure(): Unit = {
    val repairs = new AtomicInteger
    val replacementError = BspConnectionError("replacement server failed to start")
    def create(workspace: Path): BspCommunication = new BspCommunication(workspace, AutoConfig) {
      override private[protocol] def prepareSession(using SessionContext, BuildReporter, EelDescriptor) =
        if (starts.incrementAndGet() == 1) Left(BspConnectionFileError(workspace.resolve(".bsp/broken.json")))
        else Left(replacementError)

      override private[protocol] def regenerateConnectionFile(reason: RegenerationReason)(using SessionContext, BuildReporter, EelDescriptor) = {
        repairs.incrementAndGet()
        closeSession() // Simulates clicking Stop during repair.
        // A cancelled installer returns None, the same result as a failed repair.
        None
      }
    }
    val repairingJobLog = new ConcurrentLinkedQueue[String]

    withCommunication(create) { communication =>
      // Run with a progress indicator so the job can repair the connection file, as it can during import.
      val repairing = ProgressManager.getInstance().runProcess[BspJob[(Unit, Unit)]](() =>
        communication.run[Unit, Unit]((_, _) => CompletableFuture.completedFuture(()), (), (_, _) => (), repairingJobLog.add, canGenerateBspConfigFile = true),
        new EmptyProgressIndicator
      )
      assertEquals(BspTaskCancelled, Await.result(repairing.future.failed, 5.seconds))

      // Stop can cancel the job before its startup worker finishes. The follow-up job runs
      // after that worker finishes, so we can check the log for any late error message.
      val next = submit(communication)
      assertSame(replacementError, startupError(next))

      assertEquals(1, repairs.get())
      assertTrue(s"A stopped startup should not report a connection failure: $repairingJobLog", repairingJobLog.isEmpty)
    }
  }

  // The import shows these messages with the error, for example why the server cannot load the project.
  def testServerLogDuringInitializationReachesJobAndIsAttachedToItsFailure(): Unit = {
    withCommunication(communicationFor) { communication =>
      val received = Promise[String]()
      val collectLogs = (logs: List[String], notification: BspNotifications.BspNotification) => notification match {
        case BspNotifications.LogMessage(params) =>
          received.trySuccess(params.getMessage)
          logs :+ params.getMessage
        case _ => logs
      }
      val job = communication.run[Unit, List[String]](
        (_, _) => CompletableFuture.completedFuture(()), Nil, collectLogs, _ => (), canGenerateBspConfigFile = false
      )
      val requestId = server.readInitializeRequestId()
      server.logError("cannot load project")
      assertEquals("cannot load project", Await.result(received.future, 5.seconds))
      server.failInitialization(requestId, "startup failed")

      val failure = Await.result(job.future.failed, 5.seconds)
      server.answerShutdown()
      Await.result(communication.lastSessionTermination, 5.seconds)
      failure match {
        case Bsp4JJobFailure(error, logs) =>
          assertTrue(error.getMessage, error.getMessage.contains("startup failed"))
          assertEquals(List("cannot load project"), logs)
        case other =>
          fail(s"Expected Bsp4JJobFailure, got $other")
      }
    }
  }

  /** Returns the startup error that the failure of `job` wraps together with the job's BSP messages. */
  private def startupError(job: BspJob[?]): Throwable =
    Await.result(job.future.failed, 5.seconds) match {
      case Bsp4JJobFailure(error, _) => error
      case other => throw new AssertionError(s"Expected Bsp4JJobFailure, got $other", other)
    }
}
