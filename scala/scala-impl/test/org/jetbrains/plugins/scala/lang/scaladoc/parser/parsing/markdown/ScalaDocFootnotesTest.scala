package org.jetbrains.plugins.scala.lang.scaladoc.parser.parsing.markdown

import org.jetbrains.plugins.scala.ScalaVersion
import org.junit.Assert.{assertEquals, assertFalse, assertTrue}
import org.junit.Test

final class ScalaDocFootnotesTest {

  @Test
  def testScaladocVersionsThatRenderFootnotes(): Unit = {
    val rendering = Seq(
      "3.3.10-RC1", "3.3.10", "3.3.11",
      "3.9.1-RC1", "3.9.1", "3.9.2",
      "3.10.1-RC1", "3.10.1", "3.10.2", "3.11.0",
    )
    rendering.foreach { version =>
      assertTrue(version, ScalaDocFootnotes.areRenderedBy(ScalaVersion.fromString(version).get))
    }
  }

  @Test
  def testEarlierScaladocVersions(): Unit = {
    val notRendering = Seq("2.12.21", "2.13.18", "3.2.2", "3.3.9", "3.4.0", "3.8.4", "3.9.0", "3.10.0")
    notRendering.foreach { version =>
      assertFalse(version, ScalaDocFootnotes.areRenderedBy(ScalaVersion.fromString(version).get))
    }
  }

  @Test
  def testLabel(): Unit = {
    assertEquals("note", ScalaDocFootnotes.labelIn("[^note]"))
    assertEquals("note", ScalaDocFootnotes.labelIn("[^note]:"))
    assertEquals("my note", ScalaDocFootnotes.labelIn("[^ my note ]:"))
  }
}
