package org.jetbrains.plugins.scala.lang.psi.types.intrinsics

import org.jetbrains.plugins.scala.ScalaVersion
import org.jetbrains.plugins.scala.lang.psi.types.intrinsics.CompileTimeOpsIntrinsics.IsConst
import org.junit.Assert.{assertFalse, assertTrue}
import org.junit.Test

final class IsConstCompilerVersionTest {

  @Test
  def testFirstReleasesThatKeepIsConstUndecidedUntilItsOperandIsConcrete(): Unit = {
    val affected = Seq("3.3.10-RC1", "3.3.10", "3.3.11", "3.9.1-RC1", "3.9.1", "3.9.2", "3.10.0", "3.10.1", "3.11.0")
    affected.foreach { version =>
      assertTrue(version, IsConst.isUndecidedUntilConcreteIn(ScalaVersion.fromString(version).get))
    }
  }

  @Test
  def testEarlierReleases(): Unit = {
    val unaffected = Seq("3.2.2", "3.3.9", "3.4.0", "3.8.4", "3.9.0")
    unaffected.foreach { version =>
      assertFalse(version, IsConst.isUndecidedUntilConcreteIn(ScalaVersion.fromString(version).get))
    }
  }
}
