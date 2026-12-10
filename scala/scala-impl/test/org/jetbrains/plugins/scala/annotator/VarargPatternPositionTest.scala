package org.jetbrains.plugins.scala.annotator

import com.intellij.testFramework.TestIndexingModeSupporter.IndexingMode
import org.jetbrains.plugins.scala.ScalaVersion
import org.jetbrains.plugins.scala.codeInspection.ScalaAnnotatorQuickFixTestBase
import org.jetbrains.plugins.scala.util.runners.WithIndexingMode

@WithIndexingMode(mode = IndexingMode.DUMB_EMPTY_INDEX)
class VarargPatternPositionTest extends ScalaAnnotatorQuickFixTestBase {

  override protected val description = "_* can be used only for last argument"

  private val allowAdditionalHighlights = true

  def testLastPosition(): Unit =
    checkTextHasNoErrors(
      """val List(x, y@ _*) = List()"""
    )

  def testNonLastPosition(): Unit =
    checkTextHasError(
      s"""val List(x, y@ ${START}_*$END, z) = List()""", allowAdditionalHighlights
    )

  def testNonLastPosition_1(): Unit =
    checkTextHasError(
      s"""val List(y@ ${START}_*$END, z) = List()""", allowAdditionalHighlights
    )

  def testNonLastPosition_ShortVararg(): Unit =
    checkTextHasError(
      s"""val List(x, ${START}_*$END, z) = List()""", allowAdditionalHighlights
    )

  def testNonLastPosition_ShortVararg_1(): Unit =
    checkTextHasError(
      s"""val List(${START}_*$END, z) = List()""", allowAdditionalHighlights
    )
}

class VarargPatternPositionTest_Scala3 extends ScalaHighlightingTestBase {
  override protected def supportedIn(version: ScalaVersion): Boolean = version >= ScalaVersion.Latest.Scala_3_7

  def testNamedVarargBinding(): Unit = assertNoMessages(
    """case class X(xs: Int*)
      |def values(x: X): Seq[Int] = x match {
      |  case X(xs = tail*) => tail
      |}
      |def unpack(x: X): Seq[Int] = {
      |  val X(xs = tail*) = x
      |  tail
      |}""".stripMargin
  )

  def testNonFinalNamedVararg(): Unit = assertMessages(
    """case class X(n: Int, xs: Int*)
      |def values(x: X): Unit = x match {
      |  case X(n = _*, xs = _) => ()
      |}""".stripMargin,
    Message.Warning("_*", "_* can be used only for last argument")
  )
}
