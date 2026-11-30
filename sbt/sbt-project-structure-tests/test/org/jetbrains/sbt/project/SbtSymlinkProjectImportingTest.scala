package org.jetbrains.sbt.project

import com.intellij.openapi.util.io.{IoTestUtil, NioFiles}
import org.jetbrains.plugins.scala.SlowTests2
import org.jetbrains.plugins.scala.extensions.PathExt
import org.junit.Assert.{assertEquals, assertNotEquals}
import org.junit.experimental.categories.Category

import java.nio.file.{Files, Path}
import scala.compiletime.uninitialized

/**
 * Imports an sbt project that is opened through a symbolic link.
 *
 * sbt reports every project path under the real directory. The import must map these paths back to the link path,
 * so that the project has one root and not two.
 */
@Category(Array(classOf[SlowTests2]))
final class SbtSymlinkProjectImportingTest extends SbtProjectStructureImportingTestBase:

  import ProjectStructureDsl.*

  /** A temporary directory that holds only the symbolic link to the project. */
  private var linkParentDir: Path = uninitialized

  override protected def getTestDataProjectPath: String =
    generateTestProjectPath("simple")

  /** Skips the test on a machine that cannot create symbolic links e.g., Windows. */
  override protected def shouldRunTest(): Boolean =
    super.shouldRunTest() && IoTestUtil.isSymLinkCreationSupported

  /**
   * Copies the project to a real directory, as the base class does, and then makes a symbolic link to it
   * the project root. From here on [[getProjectPath]] is the link path.
   */
  override protected def setUpExternalSystemTestProjectRoot(): Unit =
    super.setUpExternalSystemTestProjectRoot()
    // The real path of the temporary directory is used, so that the link below is the only link in the project path
    linkParentDir = Files.createTempDirectory("sbt-symlink-project").toRealPath()
    val link = Files.createSymbolicLink(linkParentDir.resolve("simple"), getTestProjectPath)
    setProjectRoot(link)

  override def tearDown(): Unit =
    // The link is deleted first, because the base class sets the fields of the test to null in its tearDown
    try
      if linkParentDir != null then NioFiles.deleteRecursively(linkParentDir)
    finally
      super.tearDown()

  def testProjectOpenedThroughSymlinkHasAllModulesOnLinkPath(): Unit =
    val linkPath = getProjectPath
    assertProjectIsOpenedThroughLink(Path.of(linkPath))

    runTest(expectedProject(linkPath))

  /**
   * The modules of the `simple` test project, with all content roots on the link path.
   * The `.iml` files are expected in `.idea/modules/simple` under the link path.
   */
  private def expectedProject(linkPath: String): project =
    // The build URI is the name by which sbt knows the build. The IDE sends it back to sbt in commands,
    // so it must stay exactly as sbt reported it: on the real path.
    val realBuildUri = getTestProjectPath.toCanonicalPath.toUri
    val scalaLibraries = ProjectStructureTestUtils.expectedScalaLibraryWithScalaSdkForSbt(useEnv = true)("2.13.14")

    val root = new module("simple"):
      contentRoots := Seq(linkPath)
      excluded := Seq("target")
      sbtBuildURI := realBuildUri
      moduleFileDirectoryPath := "simple"

    val main = new module("simple.main"):
      contentRoots := Seq(
        s"$linkPath/src/main",
        s"$linkPath/target/scala-2.13/src_managed/main",
        s"$linkPath/target/scala-2.13/resource_managed/main"
      )
      sources := Seq("scala", "java")
      resources := Seq("resources")
      libraryDependencies := scalaLibraries
      sbtBuildURI := realBuildUri
      moduleFileDirectoryPath := "simple"

    val test = new module("simple.test"):
      contentRoots := Seq(
        s"$linkPath/src/test",
        s"$linkPath/target/scala-2.13/src_managed/test",
        s"$linkPath/target/scala-2.13/resource_managed/test"
      )
      testSources := Seq("scala", "java")
      testResources := Seq("resources")
      libraryDependencies := scalaLibraries
      sbtBuildURI := realBuildUri
      moduleFileDirectoryPath := "simple"

    val build = new module("simple.simple-build"):
      contentRoots := Seq(s"$linkPath/project")
      sources := Seq("")
      excluded := Seq("project/target", "target")
      moduleFileDirectoryPath := "simple"

    new project("simple"):
      libraries := scalaLibraries
      modules := Seq(root, main, test, build)

  private def assertProjectIsOpenedThroughLink(projectPath: Path): Unit =
    val realPath = getTestProjectPath
    assertNotEquals("The project path must be the link, not the real directory", realPath, projectPath)
    assertEquals("The project path must be a link to the real project directory", realPath, projectPath.toRealPath())
