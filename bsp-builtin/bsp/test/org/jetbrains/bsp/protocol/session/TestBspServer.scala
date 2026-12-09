package org.jetbrains.bsp.protocol.session

import ch.epfl.scala.bsp4j.InitializeBuildParams
import com.google.gson.{JsonElement, JsonObject, JsonParser, JsonPrimitive}
import org.jetbrains.bsp.protocol.session.GenericConnector.RemoteProcessPid
import org.jetbrains.plugins.scala.extensions.executionContext.appExecutionContext
import org.junit.Assert.assertEquals

import java.io.{EOFException, PipedInputStream, PipedOutputStream}
import java.nio.charset.StandardCharsets.UTF_8
import scala.concurrent.{Await, Future}
import scala.concurrent.duration.*

/**
 * Acts as the server end of a single BSP connection. The session uses its usual protocol over in-memory pipes.
 * Each test reads requests and sends replies explicitly so it can pause the handshake between those steps.
 */
private[session] final class TestBspServer extends AutoCloseable {
  // A whole test message fits even if the reader has not started yet.
  private val PipeSize = 64 * 1024
  private val stdin = new PipedInputStream(PipeSize)
  private val stdout = new PipedOutputStream()
  private val stderr = new PipedOutputStream()

  /** Connects a session to the other ends of this server's pipes. */
  def sessionBuilder(params: InitializeBuildParams, cleanup: () => Unit): BspSession.Builder =
    BspSession.builder(RemoteProcessPid, new PipedInputStream(stdout, PipeSize), new PipedInputStream(stderr, PipeSize),
      new PipedOutputStream(stdin), params, cleanup)

  /** Waits for the initialize request and returns the ID the server must use in its reply. */
  def readInitializeRequestId(): JsonElement = {
    val request = readMessage()
    assertEquals("build/initialize", request.get("method").getAsString)
    request.get("id")
  }

  /** Accepts the initialize request with the capabilities of an empty test server. */
  def replyInitialized(id: JsonElement): Unit = {
    send(s"""{"jsonrpc":"2.0","id":$id,"result":{"displayName":"test server","version":"1.0","bspVersion":"2.0","capabilities":{}}}""")
  }

  /** Rejects the initialize request with the given message. */
  def failInitialization(id: JsonElement, message: String): Unit = {
    send(s"""{"jsonrpc":"2.0","id":$id,"error":{"code":-32603,"message":${new JsonPrimitive(message)}}}""")
  }

  /** Sends a build/logMessage error while the initialize request is still pending. */
  def logError(message: String): Unit = {
    send(s"""{"jsonrpc":"2.0","method":"build/logMessage","params":{"type":1,"message":${new JsonPrimitive(message)}}}""")
  }

  /** Answers shutdown after consuming any cancellation of the pending initialize request. */
  def answerShutdown(): Unit = {
    var message = readMessage()
    while (message.get("method").getAsString == "$/cancelRequest") message = readMessage()
    assertEquals("build/shutdown", message.get("method").getAsString)
    val id = message.get("id")
    send(s"""{"jsonrpc":"2.0","id":$id,"result":null}""")
  }

  /** Reads the method name from the next client message. */
  def readMethod(): String = readMessage().get("method").getAsString

  /** Waits for the next byte or EOF so a missing close fails the test within five seconds. */
  def isInputAtEnd: Boolean = Await.result(Future(stdin.read()), 5.seconds) == -1

  /** Closes the server ends so pending client reads finish and further client writes fail. */
  override def close(): Unit = {
    stdin.close()
    stdout.close()
    stderr.close()
  }

  /** Reads one JSON-RPC header and the number of bytes it declares. */
  private def readMessage(): JsonObject = Await.result(Future {
    var header = ""
    while (!header.endsWith("\r\n\r\n")) {
      val next = stdin.read()
      if (next < 0) throw new EOFException("Incomplete JSON-RPC header")
      header += next.toChar
    }
    val contentLength = header.linesIterator.collectFirst {
      case s"Content-Length: $length" => length.trim.toInt
    }.get
    JsonParser.parseString(new String(stdin.readNBytes(contentLength), UTF_8)).getAsJsonObject
  }, 5.seconds)

  /** Writes a JSON-RPC message with its length in bytes. */
  private def send(content: String): Unit = {
    val bytes = content.getBytes(UTF_8)
    stdout.write(s"Content-Length: ${bytes.length}\r\n\r\n".getBytes(UTF_8))
    stdout.write(bytes)
    stdout.flush()
  }
}
