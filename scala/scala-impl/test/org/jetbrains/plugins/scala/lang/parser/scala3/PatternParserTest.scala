package org.jetbrains.plugins.scala.lang.parser.scala3

import com.intellij.psi.PsiErrorElement
import org.jetbrains.plugins.scala.ScalaVersion
import org.jetbrains.plugins.scala.extensions.PsiElementExt
import org.jetbrains.plugins.scala.lang.psi.api.base.patterns.{ScNamedConstructorArgPattern, ScSeqWildcardPattern, ScStableReferencePattern}
import org.jetbrains.plugins.scala.lang.psi.api.expr.ScThisReference
import org.jetbrains.plugins.scala.project.ScalaFeatures
import org.junit.Assert.{assertEquals, assertTrue}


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

  def testNamedVarargPatterns(): Unit = checkTree(
    """x match {
      |  case X(xs = tail*) => tail
      |  case Y(n = 0, xs = _*) => 0
      |}""".stripMargin,
    """
      |ScalaFile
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
      |          CodeReferenceElement: X
      |            PsiElement(identifier)('X')
      |          Pattern Argument List
      |            PsiElement(()('(')
      |            ScNamedConstructorArgPatternImpl(named constructor argument pattern)
      |              PsiElement(identifier)('xs')
      |              PsiWhiteSpace(' ')
      |              PsiElement(=)('=')
      |              PsiWhiteSpace(' ')
      |              SequenceWildcardPattern: tail
      |                PsiElement(identifier)('tail')
      |                PsiElement(identifier)('*')
      |            PsiElement())(')')
      |        PsiWhiteSpace(' ')
      |        PsiElement(=>)('=>')
      |        PsiWhiteSpace(' ')
      |        BlockOfExpressions
      |          ReferenceExpression: tail
      |            PsiElement(identifier)('tail')
      |      PsiWhiteSpace('\n  ')
      |      CaseClause
      |        PsiElement(case)('case')
      |        PsiWhiteSpace(' ')
      |        ConstructorPattern
      |          CodeReferenceElement: Y
      |            PsiElement(identifier)('Y')
      |          Pattern Argument List
      |            PsiElement(()('(')
      |            ScNamedConstructorArgPatternImpl(named constructor argument pattern)
      |              PsiElement(identifier)('n')
      |              PsiWhiteSpace(' ')
      |              PsiElement(=)('=')
      |              PsiWhiteSpace(' ')
      |              LiteralPattern
      |                IntegerLiteral
      |                  PsiElement(integer)('0')
      |            PsiElement(,)(',')
      |            PsiWhiteSpace(' ')
      |            ScNamedConstructorArgPatternImpl(named constructor argument pattern)
      |              PsiElement(identifier)('xs')
      |              PsiWhiteSpace(' ')
      |              PsiElement(=)('=')
      |              PsiWhiteSpace(' ')
      |              SequenceWildcardPattern: _
      |                PsiElement(_)('_')
      |                PsiElement(identifier)('*')
      |            PsiElement())(')')
      |        PsiWhiteSpace(' ')
      |        PsiElement(=>)('=>')
      |        PsiWhiteSpace(' ')
      |        BlockOfExpressions
      |          IntegerLiteral
      |            PsiElement(integer)('0')
      |    PsiWhiteSpace('\n')
      |    PsiElement(})('}')
      |""".stripMargin
  )

  def testThisAsStablePattern(): Unit = checkTree(
    """
      |class C {
      |  def self(x: C) = x match { case this => true; case _ => false }
      |  class Nested {
      |    def outer(x: C) = x match { case C.this => true; case _ => false }
      |  }
      |}
      |""".stripMargin,
    """ScalaFile
      |  PsiWhiteSpace('\n')
      |  ScClass: C
      |    AnnotationsList
      |      <empty list>
      |    Modifiers
      |      <empty list>
      |    PsiElement(class)('class')
      |    PsiWhiteSpace(' ')
      |    PsiElement(identifier)('C')
      |    PrimaryConstructor
      |      AnnotationsList
      |        <empty list>
      |      Modifiers
      |        <empty list>
      |      Parameters
      |        <empty list>
      |    PsiWhiteSpace(' ')
      |    ExtendsBlock
      |      ScTemplateBody
      |        PsiElement({)('{')
      |        PsiWhiteSpace('\n  ')
      |        ScFunctionDefinition: self
      |          AnnotationsList
      |            <empty list>
      |          Modifiers
      |            <empty list>
      |          PsiElement(def)('def')
      |          PsiWhiteSpace(' ')
      |          PsiElement(identifier)('self')
      |          Parameters
      |            ParametersClause
      |              PsiElement(()('(')
      |              Parameter: x
      |                AnnotationsList
      |                  <empty list>
      |                Modifiers
      |                  <empty list>
      |                PsiElement(identifier)('x')
      |                PsiElement(:)(':')
      |                PsiWhiteSpace(' ')
      |                ParameterType
      |                  SimpleType: C
      |                    CodeReferenceElement: C
      |                      PsiElement(identifier)('C')
      |              PsiElement())(')')
      |          PsiWhiteSpace(' ')
      |          PsiElement(=)('=')
      |          PsiWhiteSpace(' ')
      |          MatchStatement
      |            ReferenceExpression: x
      |              PsiElement(identifier)('x')
      |            PsiWhiteSpace(' ')
      |            PsiElement(match)('match')
      |            PsiWhiteSpace(' ')
      |            PsiElement({)('{')
      |            PsiWhiteSpace(' ')
      |            CaseClauses
      |              CaseClause
      |                PsiElement(case)('case')
      |                PsiWhiteSpace(' ')
      |                StableElementPattern
      |                  ThisReference
      |                    PsiElement(this)('this')
      |                PsiWhiteSpace(' ')
      |                PsiElement(=>)('=>')
      |                PsiWhiteSpace(' ')
      |                BlockOfExpressions
      |                  BooleanLiteral
      |                    PsiElement(true)('true')
      |                  PsiElement(;)(';')
      |              PsiWhiteSpace(' ')
      |              CaseClause
      |                PsiElement(case)('case')
      |                PsiWhiteSpace(' ')
      |                WildcardPattern
      |                  PsiElement(_)('_')
      |                PsiWhiteSpace(' ')
      |                PsiElement(=>)('=>')
      |                PsiWhiteSpace(' ')
      |                BlockOfExpressions
      |                  BooleanLiteral
      |                    PsiElement(false)('false')
      |            PsiWhiteSpace(' ')
      |            PsiElement(})('}')
      |        PsiWhiteSpace('\n  ')
      |        ScClass: Nested
      |          AnnotationsList
      |            <empty list>
      |          Modifiers
      |            <empty list>
      |          PsiElement(class)('class')
      |          PsiWhiteSpace(' ')
      |          PsiElement(identifier)('Nested')
      |          PrimaryConstructor
      |            AnnotationsList
      |              <empty list>
      |            Modifiers
      |              <empty list>
      |            Parameters
      |              <empty list>
      |          PsiWhiteSpace(' ')
      |          ExtendsBlock
      |            ScTemplateBody
      |              PsiElement({)('{')
      |              PsiWhiteSpace('\n    ')
      |              ScFunctionDefinition: outer
      |                AnnotationsList
      |                  <empty list>
      |                Modifiers
      |                  <empty list>
      |                PsiElement(def)('def')
      |                PsiWhiteSpace(' ')
      |                PsiElement(identifier)('outer')
      |                Parameters
      |                  ParametersClause
      |                    PsiElement(()('(')
      |                    Parameter: x
      |                      AnnotationsList
      |                        <empty list>
      |                      Modifiers
      |                        <empty list>
      |                      PsiElement(identifier)('x')
      |                      PsiElement(:)(':')
      |                      PsiWhiteSpace(' ')
      |                      ParameterType
      |                        SimpleType: C
      |                          CodeReferenceElement: C
      |                            PsiElement(identifier)('C')
      |                    PsiElement())(')')
      |                PsiWhiteSpace(' ')
      |                PsiElement(=)('=')
      |                PsiWhiteSpace(' ')
      |                MatchStatement
      |                  ReferenceExpression: x
      |                    PsiElement(identifier)('x')
      |                  PsiWhiteSpace(' ')
      |                  PsiElement(match)('match')
      |                  PsiWhiteSpace(' ')
      |                  PsiElement({)('{')
      |                  PsiWhiteSpace(' ')
      |                  CaseClauses
      |                    CaseClause
      |                      PsiElement(case)('case')
      |                      PsiWhiteSpace(' ')
      |                      StableElementPattern
      |                        ThisReference
      |                          CodeReferenceElement: C
      |                            PsiElement(identifier)('C')
      |                          PsiElement(.)('.')
      |                          PsiElement(this)('this')
      |                      PsiWhiteSpace(' ')
      |                      PsiElement(=>)('=>')
      |                      PsiWhiteSpace(' ')
      |                      BlockOfExpressions
      |                        BooleanLiteral
      |                          PsiElement(true)('true')
      |                        PsiElement(;)(';')
      |                    PsiWhiteSpace(' ')
      |                    CaseClause
      |                      PsiElement(case)('case')
      |                      PsiWhiteSpace(' ')
      |                      WildcardPattern
      |                        PsiElement(_)('_')
      |                      PsiWhiteSpace(' ')
      |                      PsiElement(=>)('=>')
      |                      PsiWhiteSpace(' ')
      |                      BlockOfExpressions
      |                        BooleanLiteral
      |                          PsiElement(false)('false')
      |                  PsiWhiteSpace(' ')
      |                  PsiElement(})('}')
      |              PsiWhiteSpace('\n  ')
      |              PsiElement(})('}')
      |        PsiWhiteSpace('\n')
      |        PsiElement(})('}')
      |  PsiWhiteSpace('\n')
      |""".stripMargin
  )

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
