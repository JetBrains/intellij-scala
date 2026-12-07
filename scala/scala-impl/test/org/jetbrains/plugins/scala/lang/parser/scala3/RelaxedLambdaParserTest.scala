package org.jetbrains.plugins.scala.lang.parser.scala3

import com.intellij.psi.PsiErrorElement
import org.jetbrains.plugins.scala.ScalaVersion
import org.jetbrains.plugins.scala.extensions.{IterableOnceExt, PsiElementExt}
import org.jetbrains.plugins.scala.lang.parser.ErrMsg
import org.jetbrains.plugins.scala.lang.psi.api.expr.{ScBlockExpr, ScFunctionExpr, ScMethodCall, ScTypedExpression}
import org.jetbrains.plugins.scala.project.{ScalaCompilerOptions, ScalaFeatures}
import org.junit.Assert.{assertEquals, assertFalse, assertTrue}

class RelaxedLambdaParserTest extends SimpleScala3ParserTestBase {
  override def scalaCodeParsingFeatures: ScalaFeatures =
    ScalaFeatures.custom(ScalaVersion.Latest.Scala_3_10, hasPreviewFlag = true)

  private def checkLambda(lambda: String, body: String): Unit = {
    val file = checkParseErrors(s"xs.map: $lambda\n  .find(_ > n)")
    val functions = file.depthFirst().filterByType[ScFunctionExpr].toSeq
    assertEquals(1, functions.size)
    assertEquals(Some(body), functions.head.result.map(_.getText))
    val calls = file.depthFirst().filterByType[ScMethodCall].toSeq
    assertEquals(2, calls.size)
    assertEquals(s"xs.map: $lambda\n  .find(_ > n)", calls.head.getText)
    assertEquals("xs.map", calls.last.getInvokedExpr.getText)
  }

  def testSingleParameter(): Unit = checkLambda("x => x + 1", "x + 1")
  def testSingleReferenceBody(): Unit = checkLambda("x => x", "x")
  def testWildcardParameter(): Unit = checkLambda("_ => 1", "1")
  def testTypedParameters(): Unit = checkLambda("(x: Int, y: Int) => x + y", "x + y")
  def testUntypedParameters(): Unit = checkLambda("(x, y) => x + y", "x + y")
  def testEmptyParameters(): Unit = checkLambda("() => 1", "1")
  def testContextFunction(): Unit = checkLambda("(x: Int) ?=> x + 1", "x + 1")
  def testErasedParameter(): Unit = checkLambda("erased x => 1", "1")

  def testReportedExample(): Unit = {
    val file = checkParseErrors(
      """def firstAbove(xs: List[Int], n: Int): Option[Int] =
        |  xs.map: x => x + 1
        |  .find(_ > n)
        |""".stripMargin
    )
    val function = file.depthFirst().filterByType[ScFunctionExpr].next()
    assertEquals(Some("x + 1"), function.result.map(_.getText))
  }

  def testLeadingInfixOperator(): Unit = {
    val file = checkParseErrors("xs.map: x => x + 1\n  ++ ys")
    val function = file.depthFirst().filterByType[ScFunctionExpr].next()
    assertEquals(Some("x + 1"), function.result.map(_.getText))
  }

  def testFollowingStatement(): Unit = {
    val file = checkParseErrors("xs.map: x => x + 1\nprintln(xs)")
    assertEquals(Seq("xs.map: x => x + 1", "println(xs)"),
      file.depthFirst().filterByType[ScMethodCall].map(_.getText).toSeq)
  }

  def testChainInBraces(): Unit = {
    val file = checkParseErrors(
      """object Main {
        |  def main(args: Array[String]): Unit = {
        |    Seq(1, 2)
        |      .map: x => x.toString
        |      .map: x => x.toString
        |      .foreach: x => println(x)
        |  }
        |}
        |""".stripMargin
    )
    assertEquals(Seq("x.toString", "x.toString", "println(x)"),
      file.depthFirst().filterByType[ScFunctionExpr].flatMap(_.result).map(_.getText).toSeq)
  }

  def testLeadingInfixOperatorInBraces(): Unit = {
    val file = checkParseErrors("{\n  xs.map: x => x\n  ++ ys\n}")
    assertEquals(Some("x"), file.depthFirst().filterByType[ScFunctionExpr].next().result.map(_.getText))
  }

  def testFollowingStatementInBraces(): Unit = {
    val file = checkParseErrors("{\n  xs.map: x => x\n  println(xs)\n}")
    assertEquals(Seq("xs.map: x => x", "println(xs)"),
      file.depthFirst().filterByType[ScMethodCall].map(_.getText).toSeq)
  }

  def testLineComment(): Unit = checkLambda("x => x + 1 // comment", "x + 1")
  def testMultilineComment(): Unit = checkLambda("x => x + 1 /* comment\n */", "x + 1")

  def testCurriedLambda(): Unit = {
    val file = checkParseErrors("fun: (x: Int) => y => x + y\n  .toString")
    assertEquals(Seq("(x: Int) => y => x + y", "y => x + y"),
      file.depthFirst().filterByType[ScFunctionExpr].map(_.getText).toSeq)
  }

  def testCurriedMultilineLambda(): Unit = {
    val file = checkParseErrors("fun: (x: Int) => y =>\n  x + y\n.toString")
    assertEquals(Seq("(x: Int) => y =>\n  x + y", "y =>\n  x + y"),
      file.depthFirst().filterByType[ScFunctionExpr].map(_.getText).toSeq)
  }

  def testCurriedMultilineLambdaInParentheses(): Unit = {
    checkParseErrors("foo(fun: (x: Int) => y =>\n  x + y\n)")
  }

  def testPolymorphicLambda(): Unit = {
    val file = checkParseErrors("fun: [T] => (x: T) => x\n  .toString()")
    assertEquals(Seq("fun: [T] => (x: T) => x\n  .toString()", "fun: [T] => (x: T) => x"),
      file.depthFirst().filterByType[ScMethodCall].map(_.getText).toSeq)
  }

  private def checkCase(clause: String, body: String): Unit = {
    val file = checkParseErrors(s"xs.collect: $clause\n  .toString")
    val block = file.depthFirst().filterByType[ScBlockExpr].next()
    val clauses = block.caseClauses.get.caseClauses
    assertEquals(1, clauses.size)
    assertEquals(Some(body), clauses.head.expr.map(_.getText))
    assertEquals(s": $clause", block.getText)
  }

  def testSingleCase(): Unit = checkCase("case x => x + 1", "x + 1")
  def testCaseWithGuard(): Unit = checkCase("case (a, b) if b > 2 => a", "a")
  def testCaseWithIndentedBody(): Unit = checkCase("case x =>\n    x + 1", "x + 1")

  def testNestedParentheses(): Unit = {
    checkParseErrors("xs.map: x => foo(\n  x,\n  x + 1\n)\n  .toString")
  }

  def testNestedBraces(): Unit = {
    checkParseErrors("xs.map: x => {\n  val y = x + 1\n  y\n}\n  .toString")
  }

  def testNestedColonLambdaInBraces(): Unit = {
    checkParseErrors("xs.map: x => { ys.map: y => y + x\n}\n  .toString")
  }

  def testIndentedLambdaBodyUnchanged(): Unit = {
    val file = checkParseErrors("xs.map: x =>\n  x + 1\n    .toString")
    val function = file.depthFirst().filterByType[ScFunctionExpr].next()
    assertEquals(Some("x + 1\n    .toString"), function.result.map(_.getText))
  }

  def testInBracesInsideParentheses(): Unit = {
    checkParseErrors("foo({ xs.map: x => x + 1\n})")
  }

  def testSingleLineLambdaMustReachEndOfLine(): Unit = {
    val endExpected = err(ErrMsg("end.of.single.line.lambda.expected"))
    checkParseErrors(s"foo({ xs.map: x => x + 1$endExpected })")
    checkParseErrors(s"xs.map: x => { ys.map: y => y + x$endExpected }")
    checkParseErrors(s"val a = { xs.map: x => x${endExpected}; 2 }")
    checkParseErrors(s"foo(xs.collect: case x => x${endExpected})")
  }

  def testSingleCaseInsideParentheses(): Unit = {
    val file = checkParseErrors("identity(xs.collect: case x => x + 1\n)")
    val clauses = file.depthFirst().filterByType[ScBlockExpr].flatMap(_.caseClauses).toList
    assertEquals(List("case x => x + 1"), clauses.map(_.getText))
  }

  def testSingleCaseInsideSingleLineLambda(): Unit = {
    val body = "x.toString + xs.collect: case y if y > 0 => y"
    val file = checkParseErrors(s"xs.map: x => $body\n  .toString")
    assertEquals(Some(body), file.depthFirst().filterByType[ScFunctionExpr].next().result.map(_.getText))
    assertTrue(file.depthFirst().filterByType[ScMethodCall].exists(_.getText == "xs.collect: case y if y > 0 => y"))
  }

  def testInIndentedBlockInsideParentheses(): Unit = {
    checkParseErrors("foo(\n  if true then\n    xs.map: x => x + 1\n)")
  }

  def testParenthesizedTypeAscription(): Unit = {
    for (code <- Seq("(x: Int => Int)", "foo(x: Int => Int)", "(x: Int ?=> Int)")) {
      val file = checkParseErrors(code)
      assertTrue(file.depthFirst().exists(_.isInstanceOf[ScTypedExpression]))
      assertFalse(file.depthFirst().exists(_.isInstanceOf[ScFunctionExpr]))
    }
  }

  def testNestedColonLambdaRejected(): Unit = {
    for (body <- Seq("y => y > 0", "y =>\n  y > 0")) {
      val code = s"xs.map: x => x.toString + xs.dropWhile: $body"
      val file = parseText(code)
      val errors = file.depthFirst().filterByType[PsiErrorElement]
      assertTrue(errors.exists(e => e.getTextOffset == code.lastIndexOf(':') &&
        e.getErrorDescription == ErrMsg("nested.single.line.lambda")))
      assertEquals(1, file.depthFirst().count(_.isInstanceOf[ScMethodCall]))
    }
  }

  def testFunctionValueIsNotColonArgument(): Unit = {
    val file = checkParseErrors("xs.map: plus1")
    assertTrue(file.depthFirst().exists(_.isInstanceOf[ScTypedExpression]))
    assertFalse(file.depthFirst().exists(_.isInstanceOf[ScMethodCall]))
  }
}

abstract class RelaxedLambdaDisabledParserTestBase extends SimpleScala3ParserTestBase {
  def testSingleLineLambdaIsTypeAscription(): Unit = {
    val file = checkParseErrors("xs.map: x => x")
    assertTrue(file.depthFirst().exists(_.isInstanceOf[ScTypedExpression]))
    assertFalse(file.depthFirst().exists(_.isInstanceOf[ScFunctionExpr]))
  }

  def testSingleLineCaseRejected(): Unit = {
    assertTrue(parseText("xs.map: case x => x").depthFirst().exists(_.isInstanceOf[PsiErrorElement]))
  }
}

class RelaxedLambdaDisabledParserTest extends RelaxedLambdaDisabledParserTestBase {
  override def scalaCodeParsingFeatures: ScalaFeatures = ScalaFeatures.onlyByVersion(ScalaVersion.Latest.Scala_3_10)
}

class RelaxedLambdaScala39ParserTest extends RelaxedLambdaDisabledParserTestBase {
  override def scalaCodeParsingFeatures: ScalaFeatures =
    ScalaFeatures.custom(ScalaVersion.Latest.Scala_3_9, hasPreviewFlag = true)
}

class RelaxedLambdaLanguageOptionParserTest extends SimpleScala3ParserTestBase {
  override def scalaCodeParsingFeatures: ScalaFeatures = {
    val version = ScalaVersion.Latest.Scala_3_9
    val options = ScalaCompilerOptions(Seq("-language:experimental.relaxedLambdaSyntax"), version.languageLevel)
    ScalaFeatures(version, options, hasMetaEnabled = false)
  }

  def testScala39ExperimentalNestedLambdas(): Unit = {
    val file = checkParseErrors("xs.map: x => x.toString + xs.dropWhile: y => y > 0")
    assertEquals(2, file.depthFirst().count(_.isInstanceOf[ScFunctionExpr]))
  }
}
