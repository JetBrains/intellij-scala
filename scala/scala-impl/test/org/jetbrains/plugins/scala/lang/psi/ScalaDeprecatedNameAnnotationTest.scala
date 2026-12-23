package org.jetbrains.plugins.scala.lang.psi

import org.jetbrains.plugins.scala.ScalaVersion
import org.junit.Assert.{assertFalse, assertTrue}
import org.junit.Test

final class ScalaDeprecatedNameAnnotationTest {

  @Test
  def testCompilersThatReadTheOldNameFromSymbolApplication(): Unit = {
    val reading = Seq(
      "2.12.21", "2.13.18",
      "3.3.10-RC1", "3.3.10", "3.3.11",
      "3.9.1-RC1", "3.9.1", "3.9.2",
      "3.10.1-RC1", "3.10.1", "3.10.2", "3.11.0",
    )
    reading.foreach { version =>
      assertTrue(version, ScalaDeprecatedNameAnnotation.readsSymbolApplication(ScalaVersion.fromString(version).get))
    }
  }

  @Test
  def testEarlierScala3Compilers(): Unit = {
    val notReading = Seq("3.2.2", "3.3.9", "3.4.0", "3.8.4", "3.9.0", "3.10.0")
    notReading.foreach { version =>
      assertFalse(version, ScalaDeprecatedNameAnnotation.readsSymbolApplication(ScalaVersion.fromString(version).get))
    }
  }
}
