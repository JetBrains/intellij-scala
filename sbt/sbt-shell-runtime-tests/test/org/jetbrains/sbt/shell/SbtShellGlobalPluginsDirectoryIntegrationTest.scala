package org.jetbrains.sbt.shell

import com.intellij.openapi.util.Disposer
import com.intellij.pom.java.LanguageLevel
import org.jetbrains.plugins.scala.SlowTests2
import org.jetbrains.plugins.scala.extensions.PathExt
import org.jetbrains.sbt.project.RequiresJdk
import org.jetbrains.sbt.settings.SbtSettings
import org.jetbrains.sbt.{SbtRuntimeTestBase, SbtVersion}
import org.junit.Assert.{assertFalse, assertTrue}
import org.junit.experimental.categories.Category

import java.nio.file.{Files, Path}
import scala.compiletime.uninitialized

/** In sbt 2 the sbt shell must not create the global plugins directory. */
@Category(Array(classOf[SlowTests2]))
@RequiresJdk(LanguageLevel.JDK_17)
class SbtShellGlobalPluginsDirectoryIntegrationTest extends SbtRuntimeTestBase {

  // A plugin from sbt-structure-extractor, which the shell injects with `addPluginSbtFile`.
  private val InjectedPlugin = "org.jetbrains.sbt.StructurePlugin"

  // The sbt global base of the test, passed with `-sbt-dir`. The test never creates it.
  private var globalBase: Path = uninitialized

  override def runInDispatchThread(): Boolean = false

  override protected def getRelativeTestProjectPath: String =
    "sbt-shell-runtime-tests/testdata/sbt/shell/sbt2MissingGlobalBase"

  override protected def setupBeforeProjectImport(): Unit = {
    super.setupBeforeProjectImport()
    injectVariable(getTestProjectPath / "project" / "build.properties", "$SBT_VERSION$", SbtVersion.Latest.Sbt_2.minor)

    globalBase = getTestProjectPath / "missing-global-base"
    val sbtSettings = SbtSettings.getInstance(getMyProject)
    // Append, to keep the cache options that the base class sets up before the import.
    sbtSettings.sbtOptions = s"""${sbtSettings.sbtOptions} -sbt-dir "${globalBase.toString.replace('\\', '/')}"""".trim
  }

  def testSbt2ShellLoadsInjectedPluginsAndDoesNotCreateGlobalPluginsDirectory(): Unit = {
    val fixture = new SbtShellTestFixture(getMyProject)
    Disposer.register(getTestRootDisposable, fixture)
    fixture.setUp()
    fixture.waitForShellReady(getMyProject)

    val plugins = SbtShellTestUtil.awaitFutureWithShellLog(
      fixture.getSbtShellCommunication.runAndCollectOutput("plugins"),
      SbtShellTestFixture.DefaultCommandWaitTimeout,
      "running `plugins` in sbt shell",
      fixture.getTestSbtShellProcessListener
    )

    assertTrue(s"The injected plugin $InjectedPlugin is not loaded:\n$plugins", plugins.contains(InjectedPlugin))
    val globalPluginsDir = globalBase / "plugins"
    assertFalse(s"The global plugins directory must not be created: $globalPluginsDir", Files.exists(globalPluginsDir))
  }
}