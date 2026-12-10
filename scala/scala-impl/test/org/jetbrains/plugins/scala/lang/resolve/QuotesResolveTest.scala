package org.jetbrains.plugins.scala.lang.resolve

import org.jetbrains.plugins.scala.lang.resolve.SimpleResolveTestBase.{REFSRC, REFTGT}
import org.jetbrains.plugins.scala.{LatestScalaVersions, ScalaVersion}

class QuotesResolveTest extends SimpleResolveTestBase {
  override protected def supportedIn(version: ScalaVersion): Boolean =
    version >= LatestScalaVersions.Scala_3

  def testTypeBindingInsideQuote(): Unit = {
    doResolveTest(
      s"""import scala.quoted.*
         |def f[T: Type](using Quotes) = Type.of[T] match {
         |  case '[type ${REFTGT}t; List[${REFSRC}t]] => true
         |  case _ => false
         |}""".stripMargin
    )
    myFixture.checkHighlighting(false, false, false)
  }

  def testTypeBindingInCaseBody(): Unit = doResolveTest(
    s"""import scala.quoted.*
       |def f[T: Type](using Quotes) = Type.of[T] match {
       |  case '[type ${REFTGT}t; List[t]] => Option.empty[${REFSRC}t]
       |}""".stripMargin
  )

  def testQuotesSimple(): Unit =
    checkTextHasNoErrors(
      """
        |import scala.quoted.*
        |object A {
        |  given scala.quoted.Quotes = ???
        |  import quotes.reflect.*
        |}
        |""".stripMargin
    )

  def testSCL20213(): Unit = checkTextHasNoErrors(
    """
      |
      |import scala.quoted.{Expr, Quotes, Type}
      |
      |object Main:
      |  def foo[T: Type](using Quotes): Expr[List[String]] =
      |    import quotes.reflect._
      |    val repr: TypeRepr = TypeRepr.of[T]
      |    val annotations1: List[Term] = repr.typeSymbol.annotations
      |    implicitly[SymbolMethods]
      |    ???
      |""".stripMargin
  )
}
