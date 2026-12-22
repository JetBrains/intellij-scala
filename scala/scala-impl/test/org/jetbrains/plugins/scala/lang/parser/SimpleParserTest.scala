package org.jetbrains.plugins.scala.lang.parser

import com.intellij.psi.PsiComment
import org.junit.Assert.{assertEquals, assertTrue}
import org.jetbrains.plugins.scala.extensions.PsiElementExt
import org.jetbrains.plugins.scala.lang.psi.api.toplevel.typedef.{ScClass, ScObject}

class SimpleParserTest extends SimpleScalaParserTestBase {
  def testSCL24750_multipleConstructorAnnotations(): Unit = checkTree(
    """class Test @throws[NoSuchElementException]("error") @throws[IndexOutOfBoundsException]("error2") (a: String)""",
    """
      |ScalaFile
      |  ScClass: Test
      |    AnnotationsList
      |      <empty list>
      |    Modifiers
      |      <empty list>
      |    PsiElement(class)('class')
      |    PsiWhiteSpace(' ')
      |    PsiElement(identifier)('Test')
      |    PsiWhiteSpace(' ')
      |    PrimaryConstructor
      |      AnnotationsList
      |        Annotation
      |          PsiElement(@)('@')
      |          AnnotationExpression
      |            ConstructorInvocation
      |              ParametrizedType: throws[NoSuchElementException]
      |                SimpleType: throws
      |                  CodeReferenceElement: throws
      |                    PsiElement(identifier)('throws')
      |                TypeArgumentsList
      |                  PsiElement([)('[')
      |                  TypeArgument
      |                    SimpleType: NoSuchElementException
      |                      CodeReferenceElement: NoSuchElementException
      |                        PsiElement(identifier)('NoSuchElementException')
      |                  PsiElement(])(']')
      |              ArgumentList
      |                PsiElement(()('(')
      |                StringLiteral
      |                  PsiElement(string content)('"error"')
      |                PsiElement())(')')
      |        PsiWhiteSpace(' ')
      |        Annotation
      |          PsiElement(@)('@')
      |          AnnotationExpression
      |            ConstructorInvocation
      |              ParametrizedType: throws[IndexOutOfBoundsException]
      |                SimpleType: throws
      |                  CodeReferenceElement: throws
      |                    PsiElement(identifier)('throws')
      |                TypeArgumentsList
      |                  PsiElement([)('[')
      |                  TypeArgument
      |                    SimpleType: IndexOutOfBoundsException
      |                      CodeReferenceElement: IndexOutOfBoundsException
      |                        PsiElement(identifier)('IndexOutOfBoundsException')
      |                  PsiElement(])(']')
      |              ArgumentList
      |                PsiElement(()('(')
      |                StringLiteral
      |                  PsiElement(string content)('"error2"')
      |                PsiElement())(')')
      |      Modifiers
      |        <empty list>
      |      PsiWhiteSpace(' ')
      |      Parameters
      |        ParametersClause
      |          PsiElement(()('(')
      |          ClassParameter: a
      |            AnnotationsList
      |              <empty list>
      |            Modifiers
      |              <empty list>
      |            PsiElement(identifier)('a')
      |            PsiElement(:)(':')
      |            PsiWhiteSpace(' ')
      |            ParameterType
      |              SimpleType: String
      |                CodeReferenceElement: String
      |                  PsiElement(identifier)('String')
      |          PsiElement())(')')
      |    ExtendsBlock
      |      <empty list>
      |""".stripMargin
  )

  def test_outdented_match_in_lambda_body(): Unit = checkParseErrors(
    """{
      |  x =>
      |    x
      |  match { case _ => 1 }
      |}""".stripMargin
  )

  def testSCL25035_shebangIsAComment(): Unit = {
    val shebang = "#!/usr/bin/env -S scala-cli shebang -q"
    val code = s"$shebang\nobject Main"
    val file = checkParseErrors(code)

    val comment = file.depthFirst().collectFirst { case comment: PsiComment => comment }.orNull
    assertTrue(
      "A first-line shebang must be represented by a PsiComment",
      comment != null
    )
    assertEquals(
      "The PsiComment must preserve the complete shebang text",
      shebang,
      comment.getText
    )
    assertTrue(
      "Scala declarations following a shebang must still be parsed",
      file.depthFirst().exists(_.isInstanceOf[ScObject])
    )
    checkTree(
      code,
      """
        |ScalaFile
        |  ScObject: Main
        |    PsiComment(comment)('#!/usr/bin/env -S scala-cli shebang -q')
        |    PsiWhiteSpace('\n')
        |    AnnotationsList
        |      <empty list>
        |    Modifiers
        |      <empty list>
        |    PsiElement(object)('object')
        |    PsiWhiteSpace(' ')
        |    PsiElement(identifier)('Main')
        |    ExtendsBlock
        |      <empty list>
        |""".stripMargin
    )
  }

  def test_parameter_named_inline(): Unit = checkTree(
    """
      |def test(inline: T) = ()
      |""".stripMargin,
    """
      |ScalaFile
      |  PsiWhiteSpace('\n')
      |  ScFunctionDefinition: test
      |    AnnotationsList
      |      <empty list>
      |    Modifiers
      |      <empty list>
      |    PsiElement(def)('def')
      |    PsiWhiteSpace(' ')
      |    PsiElement(identifier)('test')
      |    Parameters
      |      ParametersClause
      |        PsiElement(()('(')
      |        Parameter: inline
      |          AnnotationsList
      |            <empty list>
      |          Modifiers
      |            <empty list>
      |          PsiElement(identifier)('inline')
      |          PsiElement(:)(':')
      |          PsiWhiteSpace(' ')
      |          ParameterType
      |            SimpleType: T
      |              CodeReferenceElement: T
      |                PsiElement(identifier)('T')
      |        PsiElement())(')')
      |    PsiWhiteSpace(' ')
      |    PsiElement(=)('=')
      |    PsiWhiteSpace(' ')
      |    UnitExpression
      |      PsiElement(()('(')
      |      PsiElement())(')')
      |  PsiWhiteSpace('\n')
      |""".stripMargin
  )

  // SCL-18498
  def test_new_lines_after_typed_statements(): Unit = checkParseErrors(
    """
      |import scala.annotation.nowarn
      |
      |class Main {
      |
      |  (null: String): @nowarn
      |
      |  override def toString: String = "hello"
      |
      |  def foo1: String = {
      |    (null: String): @nowarn
      |
      |  }
      |
      |  def foo2(): Unit = {
      |    (null: String): @nowarn
      |    def bar1():Unit  = ???
      |    (null: String): @nowarn
      |    val x = 42
      |
      |    (null: String): @nowarn
      |
      |    def bar2():Unit  = ???
      |
      |    (null: String): @nowarn
      |
      |    val y = 42
      |
      |    (null: String): @nowarn
      |
      |    (null:
      |
      |    @nowarn
      |
      |    @nowarn
      |
      |    )
      |  }
      |}
      |""".stripMargin
  )

  // EA-246946
  def test_unfinished_id_list(): Unit = checkTree(
    """
      |var x, = 3
      |""".stripMargin,
    """
      |ScalaFile
      |  PsiWhiteSpace('\n')
      |  ScVariableDefinition: x
      |    AnnotationsList
      |      <empty list>
      |    Modifiers
      |      <empty list>
      |    PsiElement(var)('var')
      |    PsiWhiteSpace(' ')
      |    ListOfPatterns
      |      ReferencePattern: x
      |        PsiElement(identifier)('x')
      |      PsiElement(,)(',')
      |      PsiErrorElement:Expected another pattern
      |        <empty list>
      |    PsiWhiteSpace(' ')
      |    PsiElement(=)('=')
      |    PsiWhiteSpace(' ')
      |    IntegerLiteral
      |      PsiElement(integer)('3')
      |  PsiWhiteSpace('\n')
      |""".stripMargin
  )

  // SCL-16840
  def test_semicolon_error_after_first_statement(): Unit = checkTree(
    """
      |def test(): Unit = {
      |  //val dummy: String = ??? // line #1: commenting this line ...
      |
      |  if (true) {
      |    ???
      |  } if (false) { // line #2: ... will show the error here
      |    ???
      |  }
      |}
      |""".stripMargin.trim,
    """
      |ScalaFile
      |  ScFunctionDefinition: test
      |    AnnotationsList
      |      <empty list>
      |    Modifiers
      |      <empty list>
      |    PsiElement(def)('def')
      |    PsiWhiteSpace(' ')
      |    PsiElement(identifier)('test')
      |    Parameters
      |      ParametersClause
      |        PsiElement(()('(')
      |        PsiElement())(')')
      |    PsiElement(:)(':')
      |    PsiWhiteSpace(' ')
      |    SimpleType: Unit
      |      CodeReferenceElement: Unit
      |        PsiElement(identifier)('Unit')
      |    PsiWhiteSpace(' ')
      |    PsiElement(=)('=')
      |    PsiWhiteSpace(' ')
      |    BlockExpression
      |      PsiElement({)('{')
      |      PsiWhiteSpace('\n  ')
      |      PsiComment(comment)('//val dummy: String = ??? // line #1: commenting this line ...')
      |      PsiWhiteSpace('\n\n  ')
      |      IfStatement
      |        PsiElement(if)('if')
      |        PsiWhiteSpace(' ')
      |        PsiElement(()('(')
      |        BooleanLiteral
      |          PsiElement(true)('true')
      |        PsiElement())(')')
      |        PsiWhiteSpace(' ')
      |        BlockExpression
      |          PsiElement({)('{')
      |          PsiWhiteSpace('\n    ')
      |          ReferenceExpression: ???
      |            PsiElement(identifier)('???')
      |          PsiWhiteSpace('\n  ')
      |          PsiElement(})('}')
      |      PsiErrorElement:';' or newline expected
      |        <empty list>
      |      PsiWhiteSpace(' ')
      |      IfStatement
      |        PsiElement(if)('if')
      |        PsiWhiteSpace(' ')
      |        PsiElement(()('(')
      |        BooleanLiteral
      |          PsiElement(false)('false')
      |        PsiElement())(')')
      |        PsiWhiteSpace(' ')
      |        BlockExpression
      |          PsiElement({)('{')
      |          PsiWhiteSpace(' ')
      |          PsiComment(comment)('// line #2: ... will show the error here')
      |          PsiWhiteSpace('\n    ')
      |          ReferenceExpression: ???
      |            PsiElement(identifier)('???')
      |          PsiWhiteSpace('\n  ')
      |          PsiElement(})('}')
      |      PsiWhiteSpace('\n')
      |      PsiElement(})('}')
      |""".stripMargin
  )

  def test_annotations_without_target(): Unit = checkTree(
    """
      |object Test {
      |  def test = {
      |    @a
      |  }
      |  @b
      |}
      |@c
      |""".stripMargin.trim,
    """
      |ScalaFile
      |  ScObject: Test
      |    AnnotationsList
      |      <empty list>
      |    Modifiers
      |      <empty list>
      |    PsiElement(object)('object')
      |    PsiWhiteSpace(' ')
      |    PsiElement(identifier)('Test')
      |    PsiWhiteSpace(' ')
      |    ExtendsBlock
      |      ScTemplateBody
      |        PsiElement({)('{')
      |        PsiWhiteSpace('\n  ')
      |        ScFunctionDefinition: test
      |          AnnotationsList
      |            <empty list>
      |          Modifiers
      |            <empty list>
      |          PsiElement(def)('def')
      |          PsiWhiteSpace(' ')
      |          PsiElement(identifier)('test')
      |          Parameters
      |            <empty list>
      |          PsiWhiteSpace(' ')
      |          PsiElement(=)('=')
      |          PsiWhiteSpace(' ')
      |          BlockExpression
      |            PsiElement({)('{')
      |            PsiWhiteSpace('\n    ')
      |            Annotation
      |              PsiElement(@)('@')
      |              AnnotationExpression
      |                ConstructorInvocation
      |                  SimpleType: a
      |                    CodeReferenceElement: a
      |                      PsiElement(identifier)('a')
      |            PsiErrorElement:Missing statement for annotation
      |              <empty list>
      |            PsiWhiteSpace('\n  ')
      |            PsiElement(})('}')
      |        PsiWhiteSpace('\n  ')
      |        Annotation
      |          PsiElement(@)('@')
      |          AnnotationExpression
      |            ConstructorInvocation
      |              SimpleType: b
      |                CodeReferenceElement: b
      |                  PsiElement(identifier)('b')
      |        PsiErrorElement:Missing statement for annotation
      |          <empty list>
      |        PsiWhiteSpace('\n')
      |        PsiElement(})('}')
      |  PsiWhiteSpace('\n')
      |  Annotation
      |    PsiElement(@)('@')
      |    AnnotationExpression
      |      ConstructorInvocation
      |        SimpleType: c
      |          CodeReferenceElement: c
      |            PsiElement(identifier)('c')
      |  PsiErrorElement:Missing statement for annotation
      |    <empty list>
      |""".stripMargin
  )

  def test_line_comment_in_interpolated_string(): Unit = {
    val stringDelim = "\"\"\""
    checkTree(
      s"""
        |s$stringDelim
        | $${ /* blub */ }
        | $${
        |   id // comment
        | }
        |$stringDelim
        |""".stripMargin,
      s"""
        |ScalaFile
        |  PsiWhiteSpace('\\n')
        |  InterpolatedStringLiteral
        |    InterpolatedExpressionPrefix: s
        |      PsiElement(interpolated string id)('s')
        |    PsiElement(interpolated multiline string)('\"\"\"\\n ')
        |    PsiElement(interpolated string injection)('$$')
        |    BlockExpression
        |      PsiElement({)('{')
        |      PsiWhiteSpace(' ')
        |      PsiComment(BlockComment)('/* blub */')
        |      PsiWhiteSpace(' ')
        |      PsiElement(})('}')
        |    PsiElement(interpolated multiline string)('\\n ')
        |    PsiElement(interpolated string injection)('$$')
        |    BlockExpression
        |      PsiElement({)('{')
        |      PsiWhiteSpace('\\n   ')
        |      ReferenceExpression: id
        |        PsiElement(identifier)('id')
        |      PsiWhiteSpace(' ')
        |      PsiComment(comment)('// comment')
        |      PsiWhiteSpace('\\n ')
        |      PsiElement(})('}')
        |    PsiElement(interpolated multiline string)('\\n')
        |    PsiElement(interpolated string end)('\"\"\"')
        |  PsiWhiteSpace('\\n')
        |""".stripMargin
    )
  }

  def test_named_arg_using(): Unit = {
    checkTree(
      """
        |test(using = 42)
        |test(using +3)
        |test(using x y)
        |test(using)
        |""".stripMargin,
      """
        |ScalaFile
        |  PsiWhiteSpace('\n')
        |  MethodCall
        |    ReferenceExpression: test
        |      PsiElement(identifier)('test')
        |    ArgumentList
        |      PsiElement(()('(')
        |      AssignStatement
        |        ReferenceExpression: using
        |          PsiElement(identifier)('using')
        |        PsiWhiteSpace(' ')
        |        PsiElement(=)('=')
        |        PsiWhiteSpace(' ')
        |        IntegerLiteral
        |          PsiElement(integer)('42')
        |      PsiElement())(')')
        |  PsiWhiteSpace('\n')
        |  MethodCall
        |    ReferenceExpression: test
        |      PsiElement(identifier)('test')
        |    ArgumentList
        |      PsiElement(()('(')
        |      PsiElement(using)('using')
        |      PsiWhiteSpace(' ')
        |      PrefixExpression
        |        ReferenceExpression: +
        |          PsiElement(identifier)('+')
        |        IntegerLiteral
        |          PsiElement(integer)('3')
        |      PsiElement())(')')
        |  PsiWhiteSpace('\n')
        |  MethodCall
        |    ReferenceExpression: test
        |      PsiElement(identifier)('test')
        |    ArgumentList
        |      PsiElement(()('(')
        |      PsiElement(using)('using')
        |      PsiWhiteSpace(' ')
        |      PostfixExpression
        |        ReferenceExpression: x
        |          PsiElement(identifier)('x')
        |        PsiWhiteSpace(' ')
        |        ReferenceExpression: y
        |          PsiElement(identifier)('y')
        |      PsiElement())(')')
        |  PsiWhiteSpace('\n')
        |  MethodCall
        |    ReferenceExpression: test
        |      PsiElement(identifier)('test')
        |    ArgumentList
        |      PsiElement(()('(')
        |      ReferenceExpression: using
        |        PsiElement(identifier)('using')
        |      PsiElement())(')')
        |  PsiWhiteSpace('\n')
        |""".stripMargin,
    )
  }

  // SCL-22309
  def test_missing_brace_at_eof(): Unit = checkTree(
    """
      |class Foo {
      |  def bar() = {
      |}
      |""".stripMargin,
    """
      |ScalaFile
      |  PsiWhiteSpace('\n')
      |  ScClass: Foo
      |    AnnotationsList
      |      <empty list>
      |    Modifiers
      |      <empty list>
      |    PsiElement(class)('class')
      |    PsiWhiteSpace(' ')
      |    PsiElement(identifier)('Foo')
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
      |        ScFunctionDefinition: bar
      |          AnnotationsList
      |            <empty list>
      |          Modifiers
      |            <empty list>
      |          PsiElement(def)('def')
      |          PsiWhiteSpace(' ')
      |          PsiElement(identifier)('bar')
      |          Parameters
      |            ParametersClause
      |              PsiElement(()('(')
      |              PsiElement())(')')
      |          PsiWhiteSpace(' ')
      |          PsiElement(=)('=')
      |          PsiWhiteSpace(' ')
      |          BlockExpression
      |            PsiElement({)('{')
      |            PsiWhiteSpace('\n')
      |            PsiElement(})('}')
      |        PsiErrorElement:'}' expected
      |          <empty list>
      |  PsiWhiteSpace('\n')
      |""".stripMargin
  )

  // SCL-14476
  def test_minus_prefix(): Unit = checkTree(
    """
      |-1.toString
      |-1.0.toString
      |-1.0f.toString
      |-1000000000000000L.toString
      |
      |+1.toString
      |-true.toString
      |""".stripMargin,
    """
      |ScalaFile
      |  PsiWhiteSpace('\n')
      |  ReferenceExpression: -1.toString
      |    IntegerLiteral
      |      PsiElement(identifier)('-')
      |      PsiElement(integer)('1')
      |    PsiElement(.)('.')
      |    PsiElement(identifier)('toString')
      |  PsiWhiteSpace('\n')
      |  ReferenceExpression: -1.0.toString
      |    DoubleLiteral
      |      PsiElement(identifier)('-')
      |      PsiElement(double)('1.0')
      |    PsiElement(.)('.')
      |    PsiElement(identifier)('toString')
      |  PsiWhiteSpace('\n')
      |  ReferenceExpression: -1.0f.toString
      |    FloatLiteral
      |      PsiElement(identifier)('-')
      |      PsiElement(float)('1.0f')
      |    PsiElement(.)('.')
      |    PsiElement(identifier)('toString')
      |  PsiWhiteSpace('\n')
      |  ReferenceExpression: -1000000000000000L.toString
      |    LongLiteral
      |      PsiElement(identifier)('-')
      |      PsiElement(long)('1000000000000000L')
      |    PsiElement(.)('.')
      |    PsiElement(identifier)('toString')
      |  PsiWhiteSpace('\n\n')
      |  PrefixExpression
      |    ReferenceExpression: +
      |      PsiElement(identifier)('+')
      |    ReferenceExpression: 1.toString
      |      IntegerLiteral
      |        PsiElement(integer)('1')
      |      PsiElement(.)('.')
      |      PsiElement(identifier)('toString')
      |  PsiWhiteSpace('\n')
      |  PrefixExpression
      |    ReferenceExpression: -
      |      PsiElement(identifier)('-')
      |    ReferenceExpression: true.toString
      |      BooleanLiteral
      |        PsiElement(true)('true')
      |      PsiElement(.)('.')
      |      PsiElement(identifier)('toString')
      |  PsiWhiteSpace('\n')
      |""".stripMargin
  )

  def test_multi_ids_in_param(): Unit = checkTree(
    """
      |def foo(id id): Unit = 0
      |def foo(id id id: Int): Unit = 0
      |
      |class Foo(id id)
      |class Foo(id id id: Int)
      |""".stripMargin,
    """
      |ScalaFile
      |  PsiWhiteSpace('\n')
      |  ScFunctionDefinition: foo
      |    AnnotationsList
      |      <empty list>
      |    Modifiers
      |      <empty list>
      |    PsiElement(def)('def')
      |    PsiWhiteSpace(' ')
      |    PsiElement(identifier)('foo')
      |    Parameters
      |      ParametersClause
      |        PsiElement(()('(')
      |        Parameter: id
      |          AnnotationsList
      |            <empty list>
      |          Modifiers
      |            <empty list>
      |          PsiElement(identifier)('id')
      |          PsiWhiteSpace(' ')
      |          PsiErrorElement:':' expected
      |            PsiElement(identifier)('id')
      |          PsiErrorElement:':' expected
      |            <empty list>
      |        PsiElement())(')')
      |    PsiElement(:)(':')
      |    PsiWhiteSpace(' ')
      |    SimpleType: Unit
      |      CodeReferenceElement: Unit
      |        PsiElement(identifier)('Unit')
      |    PsiWhiteSpace(' ')
      |    PsiElement(=)('=')
      |    PsiWhiteSpace(' ')
      |    IntegerLiteral
      |      PsiElement(integer)('0')
      |  PsiWhiteSpace('\n')
      |  ScFunctionDefinition: foo
      |    AnnotationsList
      |      <empty list>
      |    Modifiers
      |      <empty list>
      |    PsiElement(def)('def')
      |    PsiWhiteSpace(' ')
      |    PsiElement(identifier)('foo')
      |    Parameters
      |      ParametersClause
      |        PsiElement(()('(')
      |        Parameter: id
      |          AnnotationsList
      |            <empty list>
      |          Modifiers
      |            <empty list>
      |          PsiElement(identifier)('id')
      |          PsiWhiteSpace(' ')
      |          PsiErrorElement:':' expected
      |            PsiElement(identifier)('id')
      |          PsiWhiteSpace(' ')
      |          PsiErrorElement:':' expected
      |            PsiElement(identifier)('id')
      |          PsiElement(:)(':')
      |          PsiWhiteSpace(' ')
      |          ParameterType
      |            SimpleType: Int
      |              CodeReferenceElement: Int
      |                PsiElement(identifier)('Int')
      |        PsiElement())(')')
      |    PsiElement(:)(':')
      |    PsiWhiteSpace(' ')
      |    SimpleType: Unit
      |      CodeReferenceElement: Unit
      |        PsiElement(identifier)('Unit')
      |    PsiWhiteSpace(' ')
      |    PsiElement(=)('=')
      |    PsiWhiteSpace(' ')
      |    IntegerLiteral
      |      PsiElement(integer)('0')
      |  PsiWhiteSpace('\n\n')
      |  ScClass: Foo
      |    AnnotationsList
      |      <empty list>
      |    Modifiers
      |      <empty list>
      |    PsiElement(class)('class')
      |    PsiWhiteSpace(' ')
      |    PsiElement(identifier)('Foo')
      |    PrimaryConstructor
      |      AnnotationsList
      |        <empty list>
      |      Modifiers
      |        <empty list>
      |      Parameters
      |        ParametersClause
      |          PsiElement(()('(')
      |          ClassParameter: id
      |            AnnotationsList
      |              <empty list>
      |            Modifiers
      |              <empty list>
      |            PsiElement(identifier)('id')
      |            PsiWhiteSpace(' ')
      |            PsiErrorElement:':' expected
      |              PsiElement(identifier)('id')
      |            PsiErrorElement:':' expected
      |              <empty list>
      |          PsiElement())(')')
      |    ExtendsBlock
      |      <empty list>
      |  PsiWhiteSpace('\n')
      |  ScClass: Foo
      |    AnnotationsList
      |      <empty list>
      |    Modifiers
      |      <empty list>
      |    PsiElement(class)('class')
      |    PsiWhiteSpace(' ')
      |    PsiElement(identifier)('Foo')
      |    PrimaryConstructor
      |      AnnotationsList
      |        <empty list>
      |      Modifiers
      |        <empty list>
      |      Parameters
      |        ParametersClause
      |          PsiElement(()('(')
      |          ClassParameter: id
      |            AnnotationsList
      |              <empty list>
      |            Modifiers
      |              <empty list>
      |            PsiElement(identifier)('id')
      |            PsiWhiteSpace(' ')
      |            PsiErrorElement:':' expected
      |              PsiElement(identifier)('id')
      |            PsiWhiteSpace(' ')
      |            PsiErrorElement:':' expected
      |              PsiElement(identifier)('id')
      |            PsiElement(:)(':')
      |            PsiWhiteSpace(' ')
      |            ParameterType
      |              SimpleType: Int
      |                CodeReferenceElement: Int
      |                  PsiElement(identifier)('Int')
      |          PsiElement())(')')
      |    ExtendsBlock
      |      <empty list>
      |  PsiWhiteSpace('\n')
      |""".stripMargin
  )
}
