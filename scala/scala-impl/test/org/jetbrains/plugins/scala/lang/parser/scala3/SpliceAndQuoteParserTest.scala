package org.jetbrains.plugins.scala.lang.parser.scala3

import org.jetbrains.plugins.scala.extensions.PsiElementExt
import org.jetbrains.plugins.scala.lang.psi.api.base.patterns.ScQuotedPattern
import org.junit.Assert.assertEquals

class SpliceAndQuoteParserTest  extends SimpleScala3ParserTestBase  {
  def test_spliceExpr(): Unit = checkParseErrors(
    "${ expr }"
  )

  def test_spliceStmts(): Unit = checkParseErrors(
    """
      |${
      |  val x = 38
      |  println(x)
      |}
      |""".stripMargin
  )

  def test_spliceTypeExpr(): Unit = checkParseErrors(
    "test: ${ tyexpr }"
  )

  def test_spliceIdentifier(): Unit = checkParseErrors(
    "$ident"
  )

  def test_spliceTypeIdentifier(): Unit = checkParseErrors(
    "test: $ident"
  )

  def test_quoteExpr(): Unit = checkParseErrors(
    "'{ expr }"
  )

  def test_quoteStmts(): Unit = checkParseErrors(
    """
      |'{
      |  val x = 38
      |  println(x)
      |}
      |""".stripMargin
  )

  def test_quoteTypeExpr(): Unit = checkParseErrors(
    "val x = '[ tyexpr ]"
  )

  def testQuotedTypeBlock(): Unit = {
    checkParseErrorMessages(
      """x match {
        |  case '[type t; List[t]] => 1
        |  case '[
        |    type a
        |    type b <: AnyRef
        |    (a, b)
        |  ] => 2
        |}""".stripMargin
    )
  }

  def testQuotedTypeBlockMissingResult(): Unit = {
    checkParseErrorMessages("x match { case '[type t;] => 1; case _ => 2 }", Seq("Type expected"))
  }

  def testQuotedPatternContents(): Unit = {
    val file = checkParseErrorMessages(
      """x match {
        |  case '[Int] => 1
        |  case '{ 1 } => 2
        |}""".stripMargin
    )
    val quotes = file.depthFirst().collect { case ScQuotedPattern(quoted) => quoted.getText }.toList
    assertEquals(List("'[Int]", "'{ 1 }"), quotes)
  }

  def test_quoteIdentifier(): Unit = checkParseErrors(
    "'ident"
  )

  def test_quoteTypeIdentifier(): Unit = checkParseErrors(
    "test: 'ident"
  )
}
