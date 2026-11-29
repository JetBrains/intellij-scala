package org.jetbrains.plugins.scala.lang.psi.api.expr

import org.jetbrains.plugins.scala.ScalaVersion
import org.jetbrains.plugins.scala.base.ScalaFixtureTestCase
import org.jetbrains.plugins.scala.extensions.{IterableOnceExt, PsiElementExt}
import org.jetbrains.plugins.scala.lang.psi.types.{Context, TypePresentationContext}
import org.junit.Assert.assertEquals

class MethodInvocationMatchedTypeParametersTest extends ScalaFixtureTestCase {

  override protected def supportedIn(version: ScalaVersion): Boolean =
    version.isScala3

  private def doTest(text: String, expected: Seq[(String, String)]): Unit = {
    val file = myFixture.configureByText(s"${getTestName(false)}.scala", text)

    val actual = file
      .depthFirst()
      .filterByType[MethodInvocation]
      .toSeq
      .sortBy(_.getTextRange.getEndOffset)
      .flatMap(_.matchedTypeParameters)
      .map { case (tpe, typeParameter) =>
        typeParameter.name -> tpe.presentableText(using TypePresentationContext.emptyContext, Context.Empty)
      }

    assertEquals(expected, actual)
  }

  def testSimpleInference(): Unit = doTest(
    """class A {
      |  def foo[A](a: A): Unit = ()
      |
      |  foo(1)
      |}
      |""".stripMargin,
    Seq("A" -> "Int")
  )

  def testNamedValueArguments(): Unit = doTest(
    """class A {
      |  def foo[A, B](a: A, b: B): Unit = ()
      |
      |  foo(b = "text", a = 1)
      |}
      |""".stripMargin,
    Seq("A" -> "Int", "B" -> "String")
  )

  def testTypeParameterBounds(): Unit = doTest(
    """trait Base
      |trait Derived extends Base
      |
      |def foo[A >: Base](a: A): A = ???
      |
      |val z: Base = foo(new Derived {})
      |""".stripMargin,
    Seq("A" -> "Base")
  )

  // SCL-25897: a dependent result already preserves the argument's singleton type.
  def testNestedDependentResultTypes(): Unit = doTest(
    """trait Rendering
      |trait Companion[T] {
      |  def render[R <: Rendering](r: R): r.type
      |}
      |trait Header {
      |  def companion: Companion[_]
      |  def renderValue[R <: Rendering](r: R): r.type
      |  def render[R <: Rendering](r: R): r.type = renderValue(companion.render(r))
      |}
      |""".stripMargin,
    Seq("R" -> "R", "R" -> "R")
  )

  // `A` is left uninstantiated after `foo(1)`, as a type clause follows, so the invocation, which instantiates it, is
  // `foo(1)("text")`, see testInterleavedClausesLaterClauseConstrainsTypeParameter
  def testInterleavedClauses(): Unit = doTest(
    """class A {
      |  def foo[A](a: A)[B](b: B): Unit = ()
      |
      |  foo(1)("text")
      |}
      |""".stripMargin,
    Seq("B" -> "String", "A" -> "Int")
  )

  // `bar[Int | String](1)[String]("text", "")` in the compiler: the later argument clause constrains `A` too
  def testInterleavedClausesLaterClauseConstrainsTypeParameter(): Unit = doTest(
    """class A {
      |  def bar[A](a: A)[B](b: B, c: A): Unit = ()
      |
      |  bar(1)("text", "")
      |}
      |""".stripMargin,
    Seq("B" -> "String", "A" -> "String | Int")
  )

  // `baz[Int | String](1)("")` in the compiler
  def testCurriedClausesLaterClauseConstrainsTypeParameter(): Unit = doTest(
    """class A {
      |  def baz[A](a: A)(b: A): Unit = ()
      |
      |  baz(1)("")
      |}
      |""".stripMargin,
    Seq("A" -> "String | Int")
  )

  // `f[Int](1)(given_Unrelated)` in the compiler: the type parameters are instantiated after the using clause
  def testTrailingUsingClause(): Unit = doTest(
    """class A {
      |  trait Unrelated
      |  given Unrelated = new Unrelated {}
      |
      |  def f[A](a: A)(using Unrelated): A = a
      |
      |  f(1)
      |}
      |""".stripMargin,
    Seq("A" -> "Int")
  )

  // `h[Int, String](1)(given_Conv_Int_String)` in the compiler: `A` is instantiated before the implicit search, as
  // the applied argument clause constrains it, and the found argument instantiates `B`
  def testTrailingUsingClauseInstantiatesTypeParameter(): Unit = doTest(
    """class A {
      |  trait Conv[A, B]
      |  given Conv[Int, String] = new Conv[Int, String] {}
      |
      |  def h[A, B](a: A)(using Conv[A, B]): B = ???
      |
      |  h(1)
      |}
      |""".stripMargin,
    Seq("A" -> "Int", "B" -> "String")
  )

  // `make[Int | String](1).put("")` in the compiler: the type of `make(1)` leaves `A` uninstantiated, and the application
  // of the selected `put` instantiates it
  def testSelectionQualifier(): Unit = doTest(
    """class A {
      |  class Inv[A] { def put(x: A): Inv[A] = this }
      |  def make[A](a: A): Inv[A] = ???
      |
      |  make(1).put("")
      |}
      |""".stripMargin,
    Seq("A" -> "String | Int")
  )

  def testInterleavedClauseAfterOmittedUsingClause(): Unit = doTest(
    """class A {
      |  given Int = 1
      |
      |  def foo(first: Int)(using Int)[A](second: A): A = second
      |
      |  foo(1)(2)
      |}
      |""".stripMargin,
    Seq("A" -> "Int")
  )
}
