package org.jetbrains.bsp.protocol.session

import org.eclipse.lsp4j.jsonrpc.ResponseErrorException
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode
import org.jetbrains.bsp.{BspConnectionError, BspError, BspTaskCancelled}

import scala.util.control.NonFatal

/**
 * Normalizes raw failures from BSP session initialization into the [[BspError]] values used by [[BspSession]].
 *
 * The initialization path observes errors at two Java future boundaries:
 *  1. the `buildInitialize` callback
 *  2. the later blocking wait for the initialized session.
 *
 * Java future wrappers and BSP protocol `RequestCancelled` responses should not turn a user-initiated project close
 * into a visible sync failure, so cancellation-shaped failures become [[BspTaskCancelled]].
 *
 * Non-cancellation failures are:
 *  1. preserved when already classified as [[BspError]]
 *  2. or wrapped as [[BspConnectionError]], unless the caller confirms the process exited before the reply.
 */
private[session] object BspSessionInitializationErrorNormalizer {

  /**
   * Converts failures observed by the `buildInitialize` `CompletableFuture` stage into session-domain failures.
   *
   * Java future cancellation and the BSP protocol-level cancelled-initialize response both become [[BspTaskCancelled]].<br>
   * An error response comes from the server. Only failures without a response need a process exit check.
   */
  def fromBuildInitializeFailure(
    error: Throwable,
    confirmServerExit: BspConnectionError => BspError = identity
  ): BspError =
    BspJavaFutureFailure.unwrap(error) match {
      case BspTaskCancelled =>
        BspTaskCancelled
      case responseError: ResponseErrorException if isRequestCancelled(responseError) =>
        BspTaskCancelled
      case responseError: ResponseErrorException =>
        connectionError(responseError)
      case unwrapped if BspJavaFutureFailure.isCancellation(unwrapped) =>
        BspTaskCancelled
      case bspError: BspError =>
        bspError
      case unwrapped =>
        confirmServerExit(connectionError(unwrapped))
    }

  /**
   * Converts failures observed while waiting for the initialized session future into session-domain failures.
   *
   * At this point BSP protocol failures from `buildInitialize` should already be classified by [[fromBuildInitializeFailure]],
   * so this method preserves existing [[BspError]] values and rethrows fatal causes from the future.
   */
  def fromSessionInitializationAwaitFailure(error: Throwable): BspError =
    BspJavaFutureFailure.unwrap(error) match {
      case BspTaskCancelled =>
        BspTaskCancelled
      case unwrapped if BspJavaFutureFailure.isCancellation(unwrapped) =>
        BspTaskCancelled
      case bspError: BspError =>
        bspError
      case NonFatal(unwrapped) =>
        connectionError(unwrapped)
      case fatal => throw fatal
    }

  //noinspection ReferencePassedToNls
  private def connectionError(error: Throwable): BspConnectionError =
    BspConnectionError(error.getMessage, error)

  private def isRequestCancelled(error: ResponseErrorException): Boolean = {
    val responseError = Option(error.getResponseError)
    responseError.exists(_.getCode == ResponseErrorCode.RequestCancelled.getValue)
  }
}
