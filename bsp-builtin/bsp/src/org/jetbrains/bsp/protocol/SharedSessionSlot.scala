package org.jetbrains.bsp.protocol

import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.progress.{ProgressIndicator, ProgressManager}
import com.intellij.openapi.progress.util.AbstractProgressIndicatorBase
import org.jetbrains.bsp.{BspError, BspTaskCancelled}
import org.jetbrains.bsp.protocol.session.BspSession
import org.jetbrains.plugins.scala.extensions.executionContext.appExecutionContext

import java.util.concurrent.atomic.AtomicReference
import scala.concurrent.{Future, Promise}
import scala.util.{Failure, Success, Try}
import scala.util.control.NonFatal

/**
 * Owns the one BSP session of a workspace, from its launch through initialization and normal use.
 *
 * Overlapping requests share one startup. Stop ([[close]]) cancels a running startup and the requests that wait for it.
 * The slot does not know how a session starts: each request passes its own start function.
 */
private[protocol] final class SharedSessionSlot {

  private enum SessionState {
    case Idle
    case Starting(startupIndicator: StartupProgressIndicator)
    case Ready(session: BspSession)
  }

  import SessionState.*

  private val lock = new Object
  private var state: SessionState = Idle

  /** Set by [[dispose]]. After that, every request fails with [[BspTaskCancelled]]. */
  private var disposed = false

  /**
   * Counts calls to [[close]] under the lock. Stop cancels requests still waiting to enter the session queue.
   * Replacing a disconnected session leaves the count unchanged so that session can report its failure to those requests.
   */
  private var closeCount = 0L

  /**
   * Completes when the last scheduled startup worker finishes. [[scheduleStartup]] updates this future under the lock.
   * Stop can cancel an import's waiting jobs while its worker is still writing the BSP configuration.
   * If a build starts next, its worker waits for this future before reading or changing the same files.
   */
  private var lastStartupWorker: Future[Unit] = Future.unit

  private val lastSessionTerminationRef = new AtomicReference[Future[Unit]](Future.unit)

  /** Completes when the most recently recorded session shutdown finishes. */
  def lastSessionTermination: Future[Unit] = lastSessionTerminationRef.get()

  /**
   * Reuses the live session, joins the running startup, or schedules a new startup with `start`.
   *
   * `submit` receives either the session or the startup failure. It gets the session under the lock, so Stop cannot
   * shut the session down between the check and the submit. If the caller cancelled, or Stop ran since this request,
   * the result fails with [[BspTaskCancelled]] and `submit` does not get the session.
   *
   * @param start opens a session on a background thread, under the shared startup progress indicator
   */
  def acquireAndSubmit[R](indicator: ProgressIndicator)(start: StartupProgressIndicator => Either[BspError, BspSession])
                         (submit: Try[BspSession] => Future[R]): Future[R] = lock.synchronized {
    if (disposed || indicator.isCanceled)
      return Future.failed(BspTaskCancelled)

    val closeCountAtRequest = closeCount
    val acquired = reuseOrJoinSession(indicator).getOrElse(scheduleStartup(indicator, start))
    acquired.transformWith {
      case Success(session) =>
        lock.synchronized {
          if (indicator.isCanceled || closeCount != closeCountAtRequest) Future.failed(BspTaskCancelled)
          else submit(Success(session))
        }
      case failure =>
        submit(failure)
    }
  }

  /** Returns the result this caller can share in the current state. Called under the lock. */
  private def reuseOrJoinSession(indicator: ProgressIndicator): Option[Future[BspSession]] = state match {
    case Idle                       => None
    case Starting(startupIndicator) => startupIndicator.join(indicator)
    case Ready(session)             => Option.when(session.isAlive)(Future.successful(session))
  }

  /** Registers the startup indicator under the lock. The worker waits for any previous startup worker to finish. */
  private def scheduleStartup(
    indicator: ProgressIndicator,
    start: StartupProgressIndicator => Either[BspError, BspSession]
  ): Future[BspSession] = {
    val startupIndicator = new StartupProgressIndicator(indicator)
    state = Starting(startupIndicator)

    lastStartupWorker = lastStartupWorker.andThen { case _ =>
      val outcome = runStart(startupIndicator, start)
      finishStartup(startupIndicator, outcome)
    }
    startupIndicator.result.future
  }

  /** Runs `start` under the shared progress indicator and captures any startup failure for the waiting requests. */
  private def runStart(
    startupIndicator: StartupProgressIndicator,
    start: StartupProgressIndicator => Either[BspError, BspSession]
  ): Try[BspSession] =
    try {
      ProgressManager.getInstance()
        .runProcess[Either[BspError, BspSession]](() => start(startupIndicator), startupIndicator)
        .toTry
    } catch {
      case interrupted: InterruptedException =>
        Thread.currentThread().interrupt()
        Failure(interrupted)
      case NonFatal(error) => Failure(error)
    }

  /** Gives waiting callers the startup result and closes any session still held by a cancelled or superseded startup. */
  private def finishStartup(startupIndicator: StartupProgressIndicator, outcome: Try[BspSession]): Unit = {
    val sessionToClose = lock.synchronized {
      if (state == Starting(startupIndicator)) {
        val result = if startupIndicator.isCanceled then Failure(BspTaskCancelled) else outcome
        state = result match {
          case Success(session) => Ready(session)
          case Failure(_)       => Idle
        }
        startupIndicator.complete(result)
      } else {
        startupIndicator.complete(Failure(BspTaskCancelled))
      }
    }
    sessionToClose.foreach(s => shutdownAndRecordTermination(s))
  }

  /** Stops the published session and startup requests submitted before this close. */
  def close(): Future[Unit] = {
    val closing = lock.synchronized {
      val previous = state
      closeCount += 1
      state = Idle
      previous match {
        case Idle                       => None
        case Starting(startupIndicator) => startupIndicator.cancelAndTakeSession()
        case Ready(session)             => Some(session)
      }
    }
    closing.fold(Future.successful(()))(s => shutdownAndRecordTermination(s))
  }

  /** Closes the session and rejects all later requests. */
  def dispose(): Future[Unit] = {
    lock.synchronized { disposed = true }
    close()
  }

  /** The session the IDE can observe, already during its handshake. */
  def current: Option[BspSession] = lock.synchronized {
    state match {
      case Idle                       => None
      case Starting(startupIndicator) => startupIndicator.session
      case Ready(session)             => Some(session)
    }
  }

  /** Shuts the session down and saves its [[BspSession.termination]] in [[lastSessionTermination]]. */
  private def shutdownAndRecordTermination(s: BspSession, error: Option[BspError] = None): Future[Unit] = {
    val shutdownFuture = s.shutdown(error)
    lastSessionTerminationRef.set(shutdownFuture)
    shutdownFuture
  }

  /**
   * The progress indicator shared by all callers waiting for one startup.
   * It holds the session during the handshake and delivers the startup result to the callers.
   * Stop or cancellation of all callers cancels the indicator.
   */
  final class StartupProgressIndicator private[SharedSessionSlot](first: ProgressIndicator) extends AbstractProgressIndicatorBase {
    private[SharedSessionSlot] val result: Promise[BspSession] = Promise()
    private var callers = List(first)

    /** The session held during the handshake. Accessed under the slot lock. */
    private[SharedSessionSlot] var session: Option[BspSession] = None

    /** Stores the launched session before the handshake so [[close]] can stop it during startup. */
    def publish(launched: BspSession): Unit = lock.synchronized {
      session = Some(launched)
    }

    /** Shuts down the session that failed its handshake, unless [[close]] has already taken it. */
    def discard(error: BspError): Unit = {
      val owned = lock.synchronized { takeSession() }
      owned.foreach(s => shutdownAndRecordTermination(s, Some(error)))
    }

    /** Transfers ownership to the caller. Called under the slot lock. */
    private def takeSession(): Option[BspSession] = {
      val owned = session
      session = None
      owned
    }

    /** Completes the waiting requests and returns any session to shut down on failure. Called under the slot lock. */
    private[SharedSessionSlot] def complete(outcome: Try[BspSession]): Option[BspSession] = {
      result.tryComplete(outcome)
      val ownedSession = takeSession()
      if (outcome.isFailure) ownedSession else None
    }

    /** Cancels all waiters and hands the session to Stop for shutdown. Called under the slot lock. */
    private[SharedSessionSlot] def cancelAndTakeSession(): Option[BspSession] = {
      cancel()
      complete(Failure(BspTaskCancelled))
    }

    /** Joins before startup observes cancellation of its last caller. */
    private[SharedSessionSlot] def join(indicator: ProgressIndicator): Option[Future[BspSession]] = synchronized {
      if (isCanceled) None
      else {
        callers ::= indicator
        Some(result.future)
      }
    }

    override def isCanceled: Boolean = synchronized {
      super.isCanceled || callers.forall(_.isCanceled)
    }

    override def getModalityState: ModalityState = first.getModalityState
  }
}
