package org.jetbrains.plugins.scala.lang.psi

import org.jetbrains.plugins.scala.ScalaVersion
import org.junit.Assert.{assertFalse, assertTrue}
import org.junit.Test

final class ScalaThrowsAnnotationTest {

  @Test
  def testFirstReleasesWithTargetRestrictions(): Unit = {
    val affected = Seq("3.3.10-RC1", "3.3.10", "3.3.11", "3.9.1-RC1", "3.9.1", "3.9.2",
      "3.10.1-RC1", "3.10.1", "3.10.2", "3.11.0")
    affected.foreach { version =>
      assertTrue(version, ScalaThrowsAnnotation.restrictsTargets(ScalaVersion.fromString(version).get))
    }
  }

  @Test
  def testEarlierReleasesKeepAcceptingOtherTargets(): Unit = {
    val unaffected = Seq("2.13.18", "3.3.9", "3.3.10-M1", "3.4.0", "3.8.4", "3.9.0", "3.9.1-M1", "3.10.0", "3.10.1-M1")
    unaffected.foreach { version =>
      assertFalse(version, ScalaThrowsAnnotation.restrictsTargets(ScalaVersion.fromString(version).get))
    }
  }
}
