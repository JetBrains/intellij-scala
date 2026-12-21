package org.jetbrains.plugins.scala.annotator.element

import org.jetbrains.plugins.scala.ScalaBundle
import org.jetbrains.plugins.scala.annotator.Message.Error
import org.jetbrains.plugins.scala.annotator.ScalaHighlightingTestBase
import org.jetbrains.plugins.scala.util.runners.{MultipleScalaVersionsJUnit4Runner, RunWithScalaVersions, TestScalaVersion}
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(classOf[MultipleScalaVersionsJUnit4Runner])
@RunWithScalaVersions(Array(
  TestScalaVersion.Scala_3_3_10_RC1,
  TestScalaVersion.Scala_3_9_1_RC1,
  TestScalaVersion.Scala_3_10_1_RC1
))
final class ScThrowsAnnotationAnnotatorTest extends ScalaHighlightingTestBase {

  private def invalidTarget(annotation: String): Error =
    Error(annotation, ScalaBundle.message("annotator.error.throws.invalid.target"))

  @Test
  def testInvalidDeclarations(): Unit =
    assertErrors(
      """import java.io.IOException
        |
        |@throws(classOf[IOException]) class C
        |@scala.throws[IOException] object O
        |@throws[IOException] trait T
        |
        |abstract class Members[@throws[IOException] A](@throws[IOException] val x: Int) {
        |  @throws[IOException] val value = 1
        |  @throws[IOException] var variable = 2
        |  @throws[IOException] lazy val delayed = 3
        |  @throws[IOException] val abstractValue: Int
        |  @throws[IOException] type Alias = String
        |  def parameter(@throws[IOException] i: Int): Int = i
        |  def local(): Int = {
        |    @throws[IOException] val n = 1
        |    n
        |  }
        |}
        |
        |enum E {
        |  @throws[IOException] case First
        |  @throws[IOException] case Second(n: Int)
        |}
        |""".stripMargin,
      (Seq(invalidTarget("@throws(classOf[IOException])"), invalidTarget("@scala.throws[IOException]")) ++
        Seq.fill(12)(invalidTarget("@throws[IOException]")))*
    )

  @Test
  def testMethodsAndConstructors(): Unit =
    assertNoErrors(
      """import java.io.IOException
        |
        |class C @throws(classOf[IOException]) () {
        |  @throws[IOException] def this(i: Int) = this()
        |  @throws[IOException] def method: Int = 0
        |  def outer: Int = {
        |    @throws[IOException] def local: Int = 1
        |    local
        |  }
        |}
        |
        |class Wrapped @throws[IOException]("one") @throws[IllegalStateException]("two") (n: Int)
        |trait T { @throws(classOf[IOException]) def method(): Int }
        |extension (i: Int) @throws[IOException] def extensionMethod: Int = i
        |""".stripMargin
    )

  @Test
  def testGivens(): Unit =
    assertErrors(
      """import java.io.IOException
        |
        |trait T {
        |  @throws[IOException]("plain") given plain: Int = 1
        |  @throws[IOException] given abstractGiven: Double
        |  @throws[IOException] given poly[A]: List[A] = Nil
        |  @throws[IOException] given contextual(using n: Int): String = n.toString
        |  @throws[IOException] inline given inlined: Long = 0L
        |  @throws[IOException]("structural") given structural: Ordering[Int] with {
        |    def compare(x: Int, y: Int): Int = 0
        |  }
        |}
        |""".stripMargin,
      invalidTarget("""@throws[IOException]("plain")"""),
      invalidTarget("""@throws[IOException]("structural")""")
    )

  @Test
  def testRenamedAnnotation(): Unit =
    assertErrors(
      """import java.io.IOException
        |import scala.{throws as raises}
        |@raises[IOException] class C
        |""".stripMargin,
      invalidTarget("@raises[IOException]")
    )

  @Test
  def testTypeAlias(): Unit =
    assertErrors(
      """import java.io.IOException
        |type Raises = scala.throws[IOException]
        |@Raises class C
        |""".stripMargin,
      invalidTarget("@Raises")
    )

  @Test
  def testUserDefinedAnnotation(): Unit =
    assertNoErrors(
      """class throws extends scala.annotation.StaticAnnotation
        |@throws class C
        |""".stripMargin
    )

  @Test
  def testTypeAnnotationsAndAscriptions(): Unit =
    assertNoErrors(
      """import java.io.IOException
        |
        |class C {
        |  val value: String @throws[IOException] = ""
        |  type Alias = String @throws[IOException]
        |  val ascription = (1: @throws[IOException])
        |}
        |""".stripMargin
    )
}
