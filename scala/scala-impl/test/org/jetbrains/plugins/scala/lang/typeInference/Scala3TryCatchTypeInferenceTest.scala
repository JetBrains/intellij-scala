package org.jetbrains.plugins.scala.lang.typeInference

import org.jetbrains.plugins.scala.ScalaVersion
import org.jetbrains.plugins.scala.annotator.Message.Error

class Scala3TryCatchTypeInferenceTest extends TypeInferenceTestBase {
  override protected def supportedIn(version: ScalaVersion): Boolean = version.isScala3

  private val classes =
    """trait A
      |class B extends A
      |class C extends A
      |""".stripMargin

  private def checkCommonBase(expression: String): Unit = doTest(
    s"""$classes
       |val result = $expression
       |${START}result$END
       |//A
       |""".stripMargin
  )

  def testCommonBaseOneLine(): Unit =
    checkCommonBase("try B() catch case _: Exception => C()")

  def testCommonBaseIndented(): Unit =
    checkCommonBase(
      """try B()
        |catch
        |  case _: Exception => C()""".stripMargin
    )

  def testCommonBaseBraced(): Unit =
    checkCommonBase("try B() catch { case _: Exception => C() }")

  def testMultipleHandlers(): Unit =
    checkCommonBase(
      """try B()
        |catch
        |  case _: IllegalArgumentException => B()
        |  case _: Exception => C()""".stripMargin
    )

  def testFinallyDoesNotContributeToType(): Unit =
    checkCommonBase(
      """try B()
        |catch
        |  case _: Exception => C()
        |finally println("finished")""".stripMargin
    )

  def testFunctionHandler(): Unit =
    checkCommonBase("try B() catch ((_: Throwable) => C())")

  def testBlockReturningHandler(): Unit =
    checkCommonBase(
      """try B() catch {
        |  val unrelated: PartialFunction[Throwable, String] = { case _ => "unused" }
        |  (_: Throwable) => C()
        |}""".stripMargin
    )

  def testPartialFunctionHandler(): Unit = doTest(
    s"""$classes
       |val handler: PartialFunction[Throwable, C] = { case _: Exception => C() }
       |val result = try B() catch handler
       |${START}result$END
       |//A
       |""".stripMargin
  )

  private def checkOpenTypeVariables(handler: String): Unit = doTest(
    s"""trait A
       |val values: Set[A] = ???
       |val result = try Set.empty catch $handler
       |${START}result$END
       |//Set[A]
       |""".stripMargin
  )

  def testOpenTypeVariablesOneLine(): Unit =
    checkOpenTypeVariables("case _: Exception => values")

  def testOpenTypeVariablesIndented(): Unit =
    checkOpenTypeVariables("\n  case _: Exception => values")

  def testOpenTypeVariablesBraced(): Unit =
    checkOpenTypeVariables("{ case _: Exception => values }")

  // SCL-26048
  private def checkEitherPatternMatch(handler: String): Unit = assertNoErrors(
    s"""import java.io.IOException
       |
       |def main(): Unit =
       |  val opened =
       |    try
       |      Right("text")
       |    catch $handler
       |
       |  val res = opened match
       |    case Right(channel) => Right(channel)
       |    case Left(error) => Left(error)
       |  ()
       |""".stripMargin
  )

  def testEitherPatternMatchOneLine(): Unit =
    checkEitherPatternMatch("case error: IOException => Left(error)")

  def testEitherPatternMatchIndented(): Unit =
    checkEitherPatternMatch("\n      case error: IOException => Left(error)")

  def testEitherPatternMatchBraced(): Unit =
    checkEitherPatternMatch("{ case error: IOException => Left(error) }")

  private def checkMixedPatternMatch(handler: String): Unit = assertNoErrors(
    s"""val mixed = try 1 catch $handler
       |val result = mixed match
       |  case value: Int => value
       |  case value: String => value.length
       |""".stripMargin
  )

  def testMixedPatternMatchOneLine(): Unit =
    checkMixedPatternMatch("case _: Exception => \"foo\"")

  def testMixedPatternMatchIndented(): Unit =
    checkMixedPatternMatch("\n  case _: Exception => \"foo\"")

  def testMixedPatternMatchBraced(): Unit =
    checkMixedPatternMatch("{ case _: Exception => \"foo\" }")

  private def checkMixedType(handler: String): Unit = doTest(
    s"""val mixed = ${START}try 1 catch $handler$END
       |//1 | "foo"
       |""".stripMargin
  )

  def testMixedTypeOneLine(): Unit =
    checkMixedType("case _: Exception => \"foo\"")

  def testMixedTypeIndented(): Unit =
    checkMixedType("\n  case _: Exception => \"foo\"")

  def testMixedTypeBraced(): Unit =
    checkMixedType("{ case _: Exception => \"foo\" }")

  // SCL-26442
  def testInferredCommonBaseDoesNotConformToUnion(): Unit = assertErrors(
    s"""$classes
       |val oneLine = try B() catch case _: Exception => C()
       |val indented =
       |  try B()
       |  catch
       |    case _: Exception =>
       |      C()
       |val braced = try B() catch { case _: Exception => C() }
       |
       |val invalid1: B | C = oneLine
       |val invalid2: B | C = indented
       |val invalid3: B | C = braced
       |""".stripMargin,
    Error("oneLine", "Expression of type A doesn't conform to expected type B | C"),
    Error("indented", "Expression of type A doesn't conform to expected type B | C"),
    Error("braced", "Expression of type A doesn't conform to expected type B | C")
  )
}
