package org.jetbrains.bsp.project

import com.google.gson.Gson
import com.intellij.openapi.util.io.NioFiles
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import org.jetbrains.bsp.settings.BspProjectSettings
import org.jetbrains.bsp.{BspServerExitedError, BspUtil}
import org.jetbrains.plugins.scala.build.BuildMessages
import org.junit.Assert.{assertEquals, assertTrue}

import java.nio.file.{Files, Path}
import scala.jdk.FutureConverters.*

/**
 * Checks that [[BspTask]] keeps the server's error message and startup exception in the build result
 * used to report the failure in the Build window. [[org.jetbrains.bsp.protocol.session.BspSessionInitializationTest]]
 * covers how the session passes the startup failure to the job.
 */
class BspTaskStartupFailureTest extends BasePlatformTestCase {

  def testBuildKeepsServerDiagnosticAndStartupCause(): Unit = {
    val workspace = Files.createTempDirectory("bsp-build-failure").toRealPath()
    val settings = new BspProjectSettings
    settings.setExternalProjectPath(workspace.toString)
    val bspSettings = BspUtil.bspSettings(getProject)
    bspSettings.linkProject(settings)
    try {
      val diagnostic = "Cannot load the build definition"
      val notification = s"""{"jsonrpc":"2.0","method":"build/showMessage","params":{"type":1,"message":"$diagnostic"}}"""
      Files.writeString(workspace.resolve("reply"), s"Content-Length: ${notification.length}\r\n\r\n$notification")
      // This Java program acts as the BSP server. It waits for the first byte of build/initialize,
      // sends the error message from the reply file, then exits before initialization completes.
      val server = Files.writeString(workspace.resolve("FailingBuild.java"),
        """import java.nio.file.*;
          |class FailingBuild {
          |  public static void main(String[] args) throws Exception {
          |    if (System.in.read() != -1) Files.copy(Path.of("reply"), System.out);
          |    System.out.flush();
          |  }
          |}
          |""".stripMargin)
      // The .bsp configuration tells the build task to launch the Java source file as a separate process.
      val argv = new Gson().toJson(Array(Path.of(System.getProperty("java.home"), "bin", "java").toString, server.toString))
      val config = Files.createDirectory(workspace.resolve(".bsp")).resolve("server.json")
      Files.writeString(config, s"""{"name":"test","version":"1","bspVersion":"2.1.0","languages":["scala"],"argv":$argv}""")

      val task = new BspTask(getProject, Seq(BspTask.BspTarget(workspace.toUri, workspace.resolve("target").toUri)), Nil, None)
      task.queue()
      val result = PlatformTestUtil.waitForFuture(task.resultFuture.asJava.toCompletableFuture, 30000)

      assertEquals(BuildMessages.Error, result.status)
      assertEquals(Seq(diagnostic), result.errors.map(_.getMessage))
      assertEquals(1, result.exceptions.size)
      assertTrue(result.exceptions.toString, result.exceptions.head.isInstanceOf[BspServerExitedError])
    } finally {
      bspSettings.unlinkExternalProject(settings.getExternalProjectPath)
      NioFiles.deleteRecursively(workspace)
    }
  }
}
