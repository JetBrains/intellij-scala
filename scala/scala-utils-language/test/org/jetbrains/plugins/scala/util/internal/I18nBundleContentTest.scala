package org.jetbrains.plugins.scala.util.internal

import org.junit.Assert.{assertEquals, assertTrue}
import org.junit.Test

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.Comparator
import scala.jdk.CollectionConverters._
import scala.util.Using

class I18nBundleContentTest {
  @Test
  def readsAndWritesBundleEntries(): Unit = {
    val file = Files.createTempFile("bundle-content", ".properties")
    try {
      val content = "### src/Example.scala\n# explanation\nexample.key=Example\n\n### <unused>\nold.key=Old\n"
      Files.writeString(file, content, StandardCharsets.UTF_8)
      val bundle = I18nBundleContent.read(file)
      assertEquals(Seq("example.key", "old.key"), bundle.entries.map(_.key))
      assertEquals(Seq("src/Example.scala", "<unused>"), bundle.entries.map(_.path))
      val output = new ByteArrayOutputStream()
      bundle.writeTo(output)
      assertEquals(content, output.toString(StandardCharsets.UTF_8))
    } finally Files.deleteIfExists(file)
  }

  @Test
  def findsTheBundleForAFileInAModule(): Unit = {
    val root = Files.createTempDirectory("bundle-location")
    try {
      val sourceDir = Files.createDirectories(root.resolve("src/example"))
      val source = Files.createFile(sourceDir.resolve("Use.scala"))
      Files.createFile(sourceDir.resolve("ExampleBundle.scala"))
      val messages = Files.createDirectories(root.resolve("resources/messages"))
      val bundle = Files.createFile(messages.resolve("ExampleBundle.properties"))

      val found = I18nBundleContent.findBundlePathFor(source.toString)
      assertTrue(found.isDefined)
      assertEquals(Some(bundle.toString), found.flatMap(_.bundleInfo).map(_.bundleFilePath))
      assertEquals(Some("example.ExampleBundle"), found.flatMap(_.bundleInfo).map(_.bundleQualifiedClassName))
    } finally {
      Using.resource(Files.walk(root)) { paths =>
        paths.sorted(Comparator.reverseOrder()).iterator().asScala.foreach(Files.deleteIfExists)
      }
    }
  }
}
