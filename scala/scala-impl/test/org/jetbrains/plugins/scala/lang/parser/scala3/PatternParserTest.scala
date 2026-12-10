package org.jetbrains.plugins.scala.lang.parser.scala3

import com.intellij.psi.PsiErrorElement
import org.jetbrains.plugins.scala.ScalaVersion
import org.jetbrains.plugins.scala.extensions.PsiElementExt
import org.jetbrains.plugins.scala.project.ScalaFeatures
import org.junit.Assert.assertTrue


class PatternParserTest extends SimpleScala3ParserTestBase {
  override def scalaCodeParsingFeatures: ScalaFeatures = ScalaFeatures.onlyByVersion(ScalaVersion.Latest.Scala_3_7)

  def testExtractorTypeArguments(): Unit = {
    checkParseErrorMessages(
      """x match {
        |  case path.Id[A](id) => id
        |  case extract[List[a], B](x, y) => x
        |}
        |val extract[A](x) = value
        |""".stripMargin
    )
  }

  def testMissingExtractorArgumentList(): Unit = {
    checkParseErrorMessages("x match { case Id[A] => 1; case _ => 2 }", Seq("'(' expected"))
  }

  def testExtractorTypeArgumentsRejectedInScala2(): Unit = {
    val scala2 = ScalaFeatures.onlyByVersion(ScalaVersion.Latest.Scala_2_13)
    val file = parseScalaFile("x match { case Id[A](id) => id }", scala2)
    assertTrue(file.depthFirst().exists(_.isInstanceOf[PsiErrorElement]))
  }

  def test_named_constructor_arg_patterns(): Unit = checkTree(
    """
      |x match {
      |  case Foo(a = x) =>
      |  case Foo(a = x, b = y) =>
      |  case Foo(a =  , b = y) =>
      |  case Foo(a =  , b =  ) =>
      |  case Foo(  = x,   = y) =>
      |  case Foo(a,     b = y) =>
      |  case Foo(a = x, b    ) =>
      |}
      |""".stripMargin,
    """
      |ScalaFile
      |  PsiWhiteSpace('\n')
      |  MatchStatement
      |    ReferenceExpression: x
      |      PsiElement(identifier)('x')
      |    PsiWhiteSpace(' ')
      |    PsiElement(match)('match')
      |    PsiWhiteSpace(' ')
      |    PsiElement({)('{')
      |    PsiWhiteSpace('\n  ')
      |    CaseClauses
      |      CaseClause
      |        PsiElement(case)('case')
      |        PsiWhiteSpace(' ')
      |        ConstructorPattern
      |          CodeReferenceElement: Foo
      |            PsiElement(identifier)('Foo')
      |          Pattern Argument List
      |            PsiElement(()('(')
      |            ScNamedConstructorArgPatternImpl(named constructor argument pattern)
      |              PsiElement(identifier)('a')
      |              PsiWhiteSpace(' ')
      |              PsiElement(=)('=')
      |              PsiWhiteSpace(' ')
      |              ReferencePattern: x
      |                PsiElement(identifier)('x')
      |            PsiElement())(')')
      |        PsiWhiteSpace(' ')
      |        PsiElement(=>)('=>')
      |        BlockOfExpressions
      |          <empty list>
      |      PsiWhiteSpace('\n  ')
      |      CaseClause
      |        PsiElement(case)('case')
      |        PsiWhiteSpace(' ')
      |        ConstructorPattern
      |          CodeReferenceElement: Foo
      |            PsiElement(identifier)('Foo')
      |          Pattern Argument List
      |            PsiElement(()('(')
      |            ScNamedConstructorArgPatternImpl(named constructor argument pattern)
      |              PsiElement(identifier)('a')
      |              PsiWhiteSpace(' ')
      |              PsiElement(=)('=')
      |              PsiWhiteSpace(' ')
      |              ReferencePattern: x
      |                PsiElement(identifier)('x')
      |            PsiElement(,)(',')
      |            PsiWhiteSpace(' ')
      |            ScNamedConstructorArgPatternImpl(named constructor argument pattern)
      |              PsiElement(identifier)('b')
      |              PsiWhiteSpace(' ')
      |              PsiElement(=)('=')
      |              PsiWhiteSpace(' ')
      |              ReferencePattern: y
      |                PsiElement(identifier)('y')
      |            PsiElement())(')')
      |        PsiWhiteSpace(' ')
      |        PsiElement(=>)('=>')
      |        BlockOfExpressions
      |          <empty list>
      |      PsiWhiteSpace('\n  ')
      |      CaseClause
      |        PsiElement(case)('case')
      |        PsiWhiteSpace(' ')
      |        ConstructorPattern
      |          CodeReferenceElement: Foo
      |            PsiElement(identifier)('Foo')
      |          Pattern Argument List
      |            PsiElement(()('(')
      |            ScNamedConstructorArgPatternImpl(named constructor argument pattern)
      |              PsiElement(identifier)('a')
      |              PsiWhiteSpace(' ')
      |              PsiElement(=)('=')
      |              PsiErrorElement:Pattern expected
      |                <empty list>
      |            PsiWhiteSpace('  ')
      |            PsiElement(,)(',')
      |            PsiWhiteSpace(' ')
      |            ScNamedConstructorArgPatternImpl(named constructor argument pattern)
      |              PsiElement(identifier)('b')
      |              PsiWhiteSpace(' ')
      |              PsiElement(=)('=')
      |              PsiWhiteSpace(' ')
      |              ReferencePattern: y
      |                PsiElement(identifier)('y')
      |            PsiElement())(')')
      |        PsiWhiteSpace(' ')
      |        PsiElement(=>)('=>')
      |        BlockOfExpressions
      |          <empty list>
      |      PsiWhiteSpace('\n  ')
      |      CaseClause
      |        PsiElement(case)('case')
      |        PsiWhiteSpace(' ')
      |        ConstructorPattern
      |          CodeReferenceElement: Foo
      |            PsiElement(identifier)('Foo')
      |          Pattern Argument List
      |            PsiElement(()('(')
      |            ScNamedConstructorArgPatternImpl(named constructor argument pattern)
      |              PsiElement(identifier)('a')
      |              PsiWhiteSpace(' ')
      |              PsiElement(=)('=')
      |              PsiErrorElement:Pattern expected
      |                <empty list>
      |            PsiWhiteSpace('  ')
      |            PsiElement(,)(',')
      |            PsiWhiteSpace(' ')
      |            ScNamedConstructorArgPatternImpl(named constructor argument pattern)
      |              PsiElement(identifier)('b')
      |              PsiWhiteSpace(' ')
      |              PsiElement(=)('=')
      |              PsiErrorElement:Pattern expected
      |                <empty list>
      |            PsiWhiteSpace('  ')
      |            PsiElement())(')')
      |        PsiWhiteSpace(' ')
      |        PsiElement(=>)('=>')
      |        BlockOfExpressions
      |          <empty list>
      |      PsiWhiteSpace('\n  ')
      |      CaseClause
      |        PsiElement(case)('case')
      |        PsiWhiteSpace(' ')
      |        ConstructorPattern
      |          CodeReferenceElement: Foo
      |            PsiElement(identifier)('Foo')
      |          Pattern Argument List
      |            PsiElement(()('(')
      |            PsiWhiteSpace('  ')
      |            ScNamedConstructorArgPatternImpl(named constructor argument pattern)
      |              PsiErrorElement:Identifier expected
      |                <empty list>
      |              PsiElement(=)('=')
      |              PsiWhiteSpace(' ')
      |              ReferencePattern: x
      |                PsiElement(identifier)('x')
      |            PsiElement(,)(',')
      |            PsiWhiteSpace('   ')
      |            ScNamedConstructorArgPatternImpl(named constructor argument pattern)
      |              PsiErrorElement:Identifier expected
      |                <empty list>
      |              PsiElement(=)('=')
      |              PsiWhiteSpace(' ')
      |              ReferencePattern: y
      |                PsiElement(identifier)('y')
      |            PsiElement())(')')
      |        PsiWhiteSpace(' ')
      |        PsiElement(=>)('=>')
      |        BlockOfExpressions
      |          <empty list>
      |      PsiWhiteSpace('\n  ')
      |      CaseClause
      |        PsiElement(case)('case')
      |        PsiWhiteSpace(' ')
      |        ConstructorPattern
      |          CodeReferenceElement: Foo
      |            PsiElement(identifier)('Foo')
      |          Pattern Argument List
      |            PsiElement(()('(')
      |            ReferencePattern: a
      |              PsiElement(identifier)('a')
      |            PsiElement(,)(',')
      |            PsiWhiteSpace('     ')
      |            ScNamedConstructorArgPatternImpl(named constructor argument pattern)
      |              PsiElement(identifier)('b')
      |              PsiWhiteSpace(' ')
      |              PsiElement(=)('=')
      |              PsiWhiteSpace(' ')
      |              ReferencePattern: y
      |                PsiElement(identifier)('y')
      |            PsiElement())(')')
      |        PsiWhiteSpace(' ')
      |        PsiElement(=>)('=>')
      |        BlockOfExpressions
      |          <empty list>
      |      PsiWhiteSpace('\n  ')
      |      CaseClause
      |        PsiElement(case)('case')
      |        PsiWhiteSpace(' ')
      |        ConstructorPattern
      |          CodeReferenceElement: Foo
      |            PsiElement(identifier)('Foo')
      |          Pattern Argument List
      |            PsiElement(()('(')
      |            ScNamedConstructorArgPatternImpl(named constructor argument pattern)
      |              PsiElement(identifier)('a')
      |              PsiWhiteSpace(' ')
      |              PsiElement(=)('=')
      |              PsiWhiteSpace(' ')
      |              ReferencePattern: x
      |                PsiElement(identifier)('x')
      |            PsiElement(,)(',')
      |            PsiWhiteSpace(' ')
      |            ReferencePattern: b
      |              PsiElement(identifier)('b')
      |            PsiWhiteSpace('    ')
      |            PsiElement())(')')
      |        PsiWhiteSpace(' ')
      |        PsiElement(=>)('=>')
      |        BlockOfExpressions
      |          <empty list>
      |    PsiWhiteSpace('\n')
      |    PsiElement(})('}')
      |  PsiWhiteSpace('\n')
      |""".stripMargin,
  )
}
