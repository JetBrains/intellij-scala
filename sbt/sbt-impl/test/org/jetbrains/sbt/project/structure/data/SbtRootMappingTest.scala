package org.jetbrains.sbt.project.structure.data

import com.intellij.openapi.util.io.{IoTestUtil, NioFiles}
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.platform.eel.{EelDescriptor, EelOsFamily}
import junit.framework.TestCase
import org.junit.Assert.assertEquals

import java.nio.file.{Files, Path}
import scala.compiletime.uninitialized

/** Tests [[SbtRootMapping]] with a real directory and a symbolic link to it. */
class SbtRootMappingTest extends TestCase {

  /** A temporary directory without symbolic links in its own path. It holds everything the test creates. */
  private var tempDir: Path = uninitialized

  /** The directory where the project files are. sbt reports paths under it. */
  private var realRoot: Path = uninitialized

  /** A symbolic link to [[realRoot]]. It stands for the path by which the project was opened. */
  private var linkRoot: Path = uninitialized

  override def setUp(): Unit = {
    super.setUp()
    tempDir = Files.createTempDirectory("sbt-root-mapping").toRealPath()
    realRoot = Files.createDirectories(tempDir.resolve("real").resolve("proj"))
    linkRoot = tempDir.resolve("link")
  }

  override def tearDown(): Unit =
    try NioFiles.deleteRecursively(tempDir)
    finally super.tearDown()

  /** The test passes without checks on a machine that cannot create symbolic links, for example some Windows setups. */
  override def runTest(): Unit =
    if IoTestUtil.isSymLinkCreationSupported then
      super.runTest()

  private def mappingForLink(): SbtRootMapping = {
    Files.createSymbolicLink(linkRoot, realRoot)
    SbtRootMapping.forRoot(linkRoot, LocalEelDescriptor.INSTANCE)
  }

  def testPathUnderRealRootIsMappedToOpenedRoot(): Unit = {
    val mapping = mappingForLink()
    val reported = realRoot.resolve("core").resolve("src")
    val expected = linkRoot.resolve("core").resolve("src")

    assertEquals(expected, mapping.map(reported))
    assertEquals(expected.toString, mapping.map(reported.toString))
  }

  def testRealRootIsMappedToOpenedRoot(): Unit = {
    val mapping = mappingForLink()

    assertEquals(linkRoot, mapping.map(realRoot))
  }

  def testSiblingDirectoryWithSameNamePrefixIsNotMapped(): Unit = {
    val mapping = mappingForLink()
    // "proj2" starts with the name of the real root "proj", but it is another directory
    val sibling = realRoot.resolveSibling("proj2").resolve("src")

    assertEquals(sibling, mapping.map(sibling))
  }

  def testStringOutsideRealRootIsReturnedExactlyAsGiven(): Unit = {
    val mapping = mappingForLink()
    // A trailing separator is lost when a string goes through a Path, so it shows that the string was not rebuilt
    val outside = tempDir.resolve("cache").toString + tempDir.getFileSystem.getSeparator

    assertEquals(outside, mapping.map(outside))
  }

  def testNoMappingWhenProjectIsOpenedByRealPath(): Unit = {
    val mapping = SbtRootMapping.forRoot(realRoot, LocalEelDescriptor.INSTANCE)
    val reported = realRoot.resolve("core")

    assertEquals(reported, mapping.map(reported))
    // The string must come back exactly as it was, so a trailing separator stays
    val reportedString = reported.toString + reported.getFileSystem.getSeparator
    assertEquals(reportedString, mapping.map(reportedString))
  }

  def testInvalidPathStringIsReturnedUnchanged(): Unit = {
    val mapping = mappingForLink()
    // A null character is not allowed in a path on any operating system
    val invalid = "not\u0000a path"

    assertEquals(invalid, mapping.map(invalid))
  }

  def testForRootDoesNotFailWhenProjectRootDoesNotExist(): Unit = {
    val missingRoot = tempDir.resolve("missing")
    val mapping = SbtRootMapping.forRoot(missingRoot, LocalEelDescriptor.INSTANCE)
    val reported = realRoot.resolve("core")

    assertEquals(reported, mapping.map(reported))
  }

  def testNoMappingForRemoteProject(): Unit = {
    Files.createSymbolicLink(linkRoot, realRoot)
    val remoteDescriptor = new EelDescriptor {
      override def getName: String = "remote"
      override def getOsFamily: EelOsFamily = EelOsFamily.Posix
    }
    val mapping = SbtRootMapping.forRoot(linkRoot, remoteDescriptor)
    val reported = realRoot.resolve("core")

    assertEquals(reported, mapping.map(reported))
  }
}
