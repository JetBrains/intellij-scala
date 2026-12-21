package org.jetbrains.plugins.scala
package codeInspection
package collections

import com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.plugins.scala.Tracing.Parameters
import org.jetbrains.plugins.scala.TracingSession.tracing
import org.jetbrains.plugins.scala.lang.psi.api.expr.ScMethodCall
import org.junit.Assert.{assertEquals, assertNotNull, assertTrue}

class RangeToIndicesTest extends OperationsOnCollectionInspectionTest {

  override protected val classOfInspection: Class[? <: OperationOnCollectionInspection] =
    classOf[RangeToIndicesInspection]

  override protected val hint: String =
    "Replace with seq.indices"

  // TODO Enable, SCL-19972
//  def testRange(): Unit = {
//    doTest(
//      s"val seq = Seq(1); ${START}Range(0, seq.size)$END",
//      "val seq = Seq(1); Range(0, seq.size)",
//      "val seq = Seq(1); seq.indices"
//    )
//  }

  def testUntil(): Unit = {
    doTest(
      s"val seq = Seq(1); ${START}0 until seq.size$END",
      "val seq = Seq(1); 0 until seq.size",
      "val seq = Seq(1); seq.indices"
    )
  }

  def testUntil2(): Unit = {
    doTest(
      s"val seq = Seq(1); ${START}0.until(seq.size)$END",
      "val seq = Seq(1); 0.until(seq.size)",
      "val seq = Seq(1); seq.indices"
    )
  }

  def testTo(): Unit = {
    doTest(
      s"val seq = Seq(1); ${START}0 to (seq.length - 1)$END",
      "val seq = Seq(1); 0 to (seq.length - 1)",
      "val seq = Seq(1); seq.indices"
    )
  }

  // TODO Enable, SCL-19972
//  def testArray(): Unit = {
//    doTest(
//      s"val seq = Array(1); ${START}Range(0, seq.length)$END",
//      "val seq = Array(1); Range(0, seq.length)",
//      "val seq = Array(1); seq.indices"
//    )
//  }

  def testSet(): Unit = {
    checkTextHasNoErrors("val seq = Set(1); Range(0, seq.size)")
  }

  def testQualifiedRangeApply(): Unit = {
    val call = "scala.collection.immutable.Range.apply((0), seq.size)"
    doTest(
      s"val seq = Seq(1); ${START}$call$END",
      s"val seq = Seq(1); $call",
      "val seq = Seq(1); seq.indices"
    )
  }

  def testShadowedRange(): Unit = {
    checkTextHasNoErrors(
      """object Range {
        |  def apply(start: Int, end: Int): List[Int] = List(start, end)
        |}
        |val xs = Seq(1)
        |val result = Range(0, xs.size)
        |""".stripMargin
    )
  }

  def testWrongAritySkipsApplyResolution(): Unit =
    checkApplyResolution("Range(0, xs.size, 2)", expected = false)

  def testNonzeroStartSkipsApplyResolution(): Unit =
    checkApplyResolution("Range(1, xs.size)", expected = false)

  def testParenthesizedZeroStillResolvesApply(): Unit =
    checkApplyResolution("Range((0), xs.size)", expected = true)

  private def checkApplyResolution(callText: String, expected: Boolean): Unit = {
    val source = s"val xs = Seq(1); val result = $callText"
    val file = myFixture.configureByText("RangeTest.scala", source)
    val call = PsiTreeUtil.getParentOfType(file.findElementAt(source.indexOf(callText)), classOf[ScMethodCall])
    assertNotNull(call)
    val trace = tracing(getProject, Parameters(resolve = true, filter = "Resolve: Range.apply")) {
      val simplification = RangeToIndices.getSimplification(call)
      if (!expected)
        assertTrue(simplification.isEmpty)
    }
    assertEquals(s"Apply resolution trace for $callText: $trace", expected, trace.nonEmpty)
  }
}

class RangeToIndicesScala3Test extends RangeToIndicesTest {
  override protected def supportedIn(version: ScalaVersion): Boolean =
    version == ScalaVersion.Latest.Scala_3_8
}
