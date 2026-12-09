package org.jetbrains.bsp

import com.intellij.openapi.progress.ProcessCanceledException
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError
import org.jetbrains.annotations.Nls
import org.jetbrains.bsp.protocol.session.BspServerConnector.ProcessBsp

import java.nio.file.Path

sealed trait BspError extends Exception

sealed trait BspConnectionConfigError extends BspError

case class BspErrorMessage(@Nls message: String) extends Exception(message) with BspError
case class BspResponseError(@Nls message: String, error: ResponseError) extends Exception(message) with BspError
case class BspException(@Nls message: String, cause: Throwable) extends Exception(message, cause) with BspError
case class BspConnectionError(@Nls message: String, cause: Throwable = null) extends Exception(message, cause) with BspError
/** The launched process exited before it answered `build/initialize`. `launchedWith` identifies the file used to start it. */
final class BspServerExitedError(val launchedWith: Option[ProcessBsp]) extends Exception(BspBundle.message("bsp.protocol.bsp.server.exited.before.initialization")) with BspError
case class BspConnectionFileError(connectionFile: Path, cause: Throwable = null) extends Exception(BspBundle.message("unable.to.read.bsp.connection.file.at", connectionFile), cause) with BspConnectionConfigError
case class BspInvalidAutoConfigError(path: Path) extends Exception(BspBundle.message("unable.to.automatically.determine.bsp.connection.configuration.in", path)) with BspConnectionConfigError
case class BspSessionCreationError(@Nls message: String, cause: Throwable) extends Exception(message, cause) with BspConnectionConfigError
case object BspNoJdkConfiguredError extends Exception(BspBundle.message("unable.to.detect.any.JDK.on.machine")) with BspError
case object BspTaskCancelled extends ProcessCanceledException with BspError
