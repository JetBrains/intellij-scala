package org.jetbrains.bsp

import com.intellij.task.ProjectTaskManager
import com.intellij.testFramework.PlatformTestUtil
import org.jetbrains.plugins.scala.SlowTests2
import org.jetbrains.plugins.scala.build.BuildDiagnosticsCollector
import org.jetbrains.sbt.SbtVersion
import org.junit.Assert.{assertFalse, assertTrue}
import org.junit.experimental.categories.Category

import java.nio.file.{Files, StandardOpenOption}
import scala.concurrent.duration.{DurationInt, FiniteDuration}

/**
 * Runs Rebuild Project on an sbt project imported over BSP.
 *
 * In a project with shared sources, the synthetic "(foo+bar) (shared)" module has the targets of `foo` and `bar`,
 * so the IDE can ask to clean the same target twice. sbt 1.x then answers "not cleaned" and the rebuild stops (SCL-20943).
 */
@Category(Array(classOf[SlowTests2]))
class SbtOverBspRebuildProjectTest extends SbtOverBspProjectImportingTestBase {

  private val RebuildTimeout: FiniteDuration = 5.minutes

  // sbt 2.x counts the cleaned targets in another way and does not have this problem.
  override protected def sbtVersionToInject: Option[SbtVersion] = Some(SbtVersion.Latest.Sbt_1)

  /** Records successful BSP clean requests in the temporary project. */
  override protected def setupBeforeProjectImport(): Unit = {
    Files.writeString(
      getTestProjectPath.resolve("build.sbt"),
      """
        |bspBuildTargetCleanCache := {
        |  bspBuildTargetCleanCache.evaluated
        |  IO.touch((ThisBuild / baseDirectory).value / "bsp-clean-ran")
        |}
        |""".stripMargin,
      StandardOpenOption.APPEND
    )
    super.setupBeforeProjectImport()
  }

  def testSharedSources(): Unit = {
    importProject(false)

    val cleanMarker = getTestProjectPath.resolve("bsp-clean-ran")
    Files.deleteIfExists(cleanMarker)

    val (result, diagnostics) = BuildDiagnosticsCollector.capture(getMyProject) {
      val rebuild = ProjectTaskManager.getInstance(getMyProject).rebuildAllModules()
      PlatformTestUtil.waitForPromise(rebuild, RebuildTimeout.toMillis)
    }

    assertFalse(s"Rebuild Project was aborted.${diagnostics.rendered}", result.isAborted)
    assertFalse(s"Rebuild Project had errors.${diagnostics.rendered}", result.hasErrors)
    assertTrue(s"Rebuild Project did not send a BSP clean request.${diagnostics.rendered}", Files.exists(cleanMarker))
  }
}
