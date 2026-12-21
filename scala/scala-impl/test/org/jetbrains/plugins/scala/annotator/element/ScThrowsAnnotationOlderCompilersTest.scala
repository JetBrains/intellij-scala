package org.jetbrains.plugins.scala.annotator.element

import org.jetbrains.plugins.scala.annotator.ScalaHighlightingTestBase
import org.jetbrains.plugins.scala.lang.psi.api.ScalaFile
import org.jetbrains.plugins.scala.util.runners.{MultipleScalaVersionsJUnit4Runner, RunWithScalaVersions, TestScalaVersion}
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(classOf[MultipleScalaVersionsJUnit4Runner])
@RunWithScalaVersions(Array(TestScalaVersion.Scala_2_13, TestScalaVersion.Scala_3_8))
final class ScThrowsAnnotationOlderCompilersTest extends ScalaHighlightingTestBase {

  @Test
  def testLazyValCanDeclareThrows(): Unit = {
    assertNoErrors(
      """import java.io.IOException
        |
        |class C {
        |  @throws[IOException] lazy val value = 1
        |}
        |""".stripMargin
    )

    if (version.isScala3) {
      // Scala 3.8 emits a throws clause on the lazy val getter.
      val scalaFile = getFixture.getFile.asInstanceOf[ScalaFile]
      val methods = scalaFile.typeDefinitions.head.findMethodsByName("value", false)
      assertEquals(1, methods.length)
      val exceptionTypes = methods.head.getThrowsList.getReferencedTypes
      assertEquals(Seq("java.io.IOException"), exceptionTypes.toSeq.map(_.getCanonicalText))
    }
  }
}
