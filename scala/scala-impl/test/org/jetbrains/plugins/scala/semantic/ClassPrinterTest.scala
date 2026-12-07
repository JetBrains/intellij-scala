package org.jetbrains.plugins.scala.semantic

import org.jetbrains.plugins.scala.base.ScalaLightCodeInsightFixtureTestCase
import org.jetbrains.plugins.scala.extensions.*
import org.jetbrains.plugins.scala.lang.psi.api.toplevel.typedef.ScTypeDefinition
import org.jetbrains.plugins.scala.{ScalaVersion, TypecheckerTests}
import org.junit.Assert.assertEquals
import org.junit.experimental.categories.Category

@Category(Array(classOf[TypecheckerTests]))
class ClassPrinterTest extends ScalaLightCodeInsightFixtureTestCase {
  override protected def supportedIn(version: ScalaVersion): Boolean = version.isScala3

  def testJavaAnnotationArguments(): Unit = {
    myFixture.addClass("package example; public @interface Flag { String issue(); }")
    doTest(
      """package example
        |@Flag(issue = "test")
        |class Test
        |""",
      """package example
        |
        |@example.Flag(issue = "test")
        |class Test
        |"""
    )
  }

  def testTraitSuperclassWithoutArguments(): Unit = doTest(
    """package example
      |class Parent(n: Int)
      |trait Test extends Parent
      |""",
    """package example
      |
      |trait Test extends example.Parent
      |"""
  )

  def testJavaAnnotationPositionalArgumentAndOmittedDefault(): Unit = {
    myFixture.addClass("package example; public @interface Flag { int count() default 1; String value(); }")
    doTest(
      """package example
        |@Flag("test") class Test
        |""",
      """package example
        |
        |@example.Flag("test")
        |class Test
        |"""
    )
  }

  def testJavaAnnotationNamedArgumentsRetainSourceOrder(): Unit = {
    myFixture.addClass("package example; public @interface Flag { String value(); int count() default 1; }")
    doTest(
      """package example
        |@Flag(count = 2, value = "test") class Test
        |""",
      """package example
        |
        |@example.Flag(count = 2, value = "test")
        |class Test
        |"""
    )
  }

  def testJavaAnnotationDefaultsAreNotPrinted(): Unit = {
    myFixture.addClass("package example; public @interface Flag { String value() default \"test\"; }")
    doTest(
      """package example
        |@Flag class Test
        |""",
      """package example
        |
        |@example.Flag
        |class Test
        |"""
    )
  }

  def testSuperclassImplicitArguments(): Unit = doTest(
    """package example
      |class Parent(n: Int)(implicit m: Int)
      |class Test extends Parent(1)(2)
      |""",
    """package example
      |
      |class Test extends example.Parent(1)(using 2)
      |"""
  )

  def testSuperclassInferredImplicitArguments(): Unit = doTest(
    """package example
      |object Defaults {
      |  implicit val n: Int = 2
      |}
      |import Defaults.n
      |class Parent(n: Int)(implicit m: Int)
      |class Test extends Parent(1)
      |""",
    """package example
      |
      |class Test extends example.Parent(1)(using example.Defaults.n)
      |"""
  )

  def testSuperclassUsingArguments(): Unit = doTest(
    """package example
      |class Parent(n: Int)(using m: Int)
      |class Test extends Parent(1)(using 2)
      |""",
    """package example
      |
      |class Test extends example.Parent(1)(using 2)
      |"""
  )

  def testOmittedEmptyConstructorClauseBeforeUsing(): Unit = doTest(
    """package example
      |class Foo()(using x: Int)
      |object Defaults {
      |  given v: Int = 1
      |}
      |import Defaults.v
      |class Test extends Foo {
      |  def foo: Foo = new Foo
      |}
      |""",
    """package example
      |
      |class Test extends example.Foo()(using example.Defaults.v) {
      |  def foo: example.Foo =
      |    new example.Foo()(using example.Defaults.v)
      |}
      |"""
  )

  def testSuperclassLeadingUsingArguments(): Unit = doTest(
    """package example
      |class Parent(using n: Int)
      |class Test extends Parent(using 1)
      |""",
    """package example
      |
      |class Test extends example.Parent(using 1)
      |"""
  )

  def testOmittedEmptyConstructorClauseBeforeExplicitUsing(): Unit = doTest(
    """package example
      |class Foo()(using x: Int)
      |class Test extends Foo(using 2) {
      |  def foo: Foo = new Foo(using 3)
      |}
      |""",
    """package example
      |
      |class Test extends example.Foo()(using 2) {
      |  def foo: example.Foo =
      |    new example.Foo()(using 3)
      |}
      |"""
  )

  def testOmittedEmptyConstructorClausesBeforeExplicitUsing(): Unit = doTest(
    """package example
      |class Foo()()(using x: Int)()(using y: String)
      |class Test extends Foo(using 2)(using "parent") {
      |  def foo: Foo = new Foo()(using 3)(using "new")
      |}
      |""",
    """package example
      |
      |class Test extends example.Foo()()(using 2)()(using "parent") {
      |  def foo: example.Foo =
      |    new example.Foo()()(using 3)()(using "new")
      |}
      |"""
  )

  def testNewExpressionImplicitArguments(): Unit = doTest(
    """package example
      |class Parent(n: Int)(implicit m: Int)
      |class Test {
      |  def parent: Parent = new Parent(1)(2)
      |}
      |""",
    """package example
      |
      |class Test {
      |  def parent: example.Parent =
      |    new example.Parent(1)(using 2)
      |}
      |"""
  )

  def testNewExpressionDefaultArgumentsWithoutParentheses(): Unit = doTest(
    """package example
      |class Parent(n: Int = 1)
      |class Test {
      |  def parent: Parent = new Parent
      |}
      |""",
    """package example
      |
      |class Test {
      |  def parent: example.Parent =
      |    new example.Parent()
      |}
      |"""
  )

  // The type parameters of the conversion, which are left uninstantiated until the selected member is invoked
  // in Scala 3, are written as the invocation instantiates them
  def testImplicitConversionTypeArgumentsInstantiatedByMemberArguments(): Unit = doTest(
    """package example
      |class Test {
      |  def pair = "a" -> 1
      |}
      |""",
    """package example
      |
      |class Test {
      |  def pair: (java.lang.String, Int) =
      |    scala.Predef.ArrowAssoc[java.lang.String]("a").->[Int](1)
      |}
      |"""
  )

  def testImplicitConversionTypeArgumentsInstantiatedByMemberArgumentsWithoutTypeParameters(): Unit = doTest(
    """package example
      |class Box[+T]
      |object Box {
      |  implicit class BoxOps[T](box: Box[T]) {
      |    def add(t: T): BoxOps[T] = this
      |  }
      |}
      |class Test {
      |  def added = new Box[String].add("b")
      |}
      |""",
    """package example
      |
      |class Test {
      |  def added: example.Box.BoxOps[java.lang.String] =
      |    example.Box.BoxOps[java.lang.String](new example.Box[scala.Predef.String]()).add("b")
      |}
      |"""
  )

  def testImplicitConversionTypeArgumentsInstantiatedByParameterlessMember(): Unit = doTest(
    """package example
      |class Box[+T]
      |object Box {
      |  implicit class BoxOps[T](box: Box[T]) {
      |    def toList: List[T] = Nil
      |  }
      |}
      |class Test {
      |  def list = new Box[String].toList
      |}
      |""",
    """package example
      |
      |class Test {
      |  def list: scala.collection.immutable.List[java.lang.String] =
      |    example.Box.BoxOps[java.lang.String](new example.Box[scala.Predef.String]()).toList
      |}
      |"""
  )

  def testImplicitConversionTypeArgumentsWidenedByMemberArguments(): Unit = doTest(
    """package example
      |class Box[+T]
      |object Box {
      |  implicit class BoxOps[T](box: Box[T]) {
      |    def add(t: T): BoxOps[T] = this
      |    def self: BoxOps[T] = this
      |    def toList: List[T] = Nil
      |  }
      |}
      |class Test {
      |  def widened = new Box[String].add(1)
      |  def chained = new Box[String].self.add(1)
      |  def chainedList = new Box[String].self.toList
      |}
      |""",
    """package example
      |
      |class Test {
      |  def widened: example.Box.BoxOps[Int | java.lang.String] =
      |    example.Box.BoxOps[Int | java.lang.String](new example.Box[scala.Predef.String]()).add(1)
      |
      |  def chained: example.Box.BoxOps[Int | java.lang.String] =
      |    example.Box.BoxOps[Int | java.lang.String](new example.Box[scala.Predef.String]()).self.add(1)
      |
      |  def chainedList: scala.collection.immutable.List[java.lang.String] =
      |    example.Box.BoxOps[java.lang.String](new example.Box[scala.Predef.String]()).self.toList
      |}
      |"""
  )

  def testImplicitConversionTypeArgumentsInBoundOfMemberTypeParameter(): Unit = doTest(
    """package example
      |class Lazy[A]
      |object Lazy {
      |  implicit def toPrepender[A](l: => Lazy[A]): Prepender[A] = new Prepender(l)
      |  class Prepender[A](l: => Lazy[A]) {
      |    def #::[B >: A](elem: => B): Lazy[B] = new Lazy[B]
      |  }
      |}
      |class Test {
      |  def prepended(l: Lazy[String]) = 1 #:: l
      |}
      |""",
    """package example
      |
      |class Test {
      |  def prepended(l: example.Lazy[scala.Predef.String]): example.Lazy[Int | java.lang.String] =
      |    example.Lazy.toPrepender[java.lang.String](l).#::[Int | java.lang.String](1)
      |}
      |"""
  )

  def testImplicitConversionTypeArgumentsOfPlaceholderReceiver(): Unit = doTest(
    """package example
      |class Box[+T]
      |object Box {
      |  implicit class BoxOps[T](box: Box[T]) {
      |    def toList: List[T] = Nil
      |  }
      |}
      |class Test {
      |  def lists(boxes: List[Box[String]]) = boxes.map(_.toList)
      |}
      |""",
    """package example
      |
      |class Test {
      |  def lists(boxes: scala.List[example.Box[scala.Predef.String]]): scala.collection.immutable.List[scala.collection.immutable.List[java.lang.String]] =
      |    boxes.map[scala.collection.immutable.List[java.lang.String]](example.Box.BoxOps[java.lang.String](_: example.Box[java.lang.String]).toList)
      |}
      |"""
  )

  // The type arguments of the conversion refer to the type parameters, which the converted qualifier leaves
  // uninstantiated, `A` of `of` and `C` of `andThen`
  private val invPrelude =
    """package example
      |class Inv[A]
      |object Inv {
      |  implicit class InvOps[A](x: Inv[A]) {
      |    def asList: List[A] = Nil
      |    def andThen[C](f: A => C): Inv[C] = new Inv[C]
      |  }
      |  def of[A](a: A): Inv[A] = new Inv[A]
      |}
      |"""

  def testImplicitConversionTypeArgumentsOfQualifierTypeParameters(): Unit = doTest(
    invPrelude +
      """class Test {
        |  def asList(inv: Inv[Int]) = Inv.of(inv).andThen(_.toString).asList
        |}
        |""",
    """package example
      |
      |class Test {
      |  def asList(inv: example.Inv[Int]): scala.collection.immutable.List[java.lang.String] =
      |    example.Inv.InvOps[java.lang.String](example.Inv.InvOps[example.Inv[Int]](example.Inv.of[example.Inv[Int]](inv)).andThen[java.lang.String]((_: example.Inv[Int]).toString())).asList
      |}
      |"""
  )

  def testImplicitConversionTypeArgumentsOfChainedConversions(): Unit = doTest(
    invPrelude +
      """class Test {
        |  def chained(inv: Inv[Int]) = inv.andThen(_.toString).andThen(_.length)
        |}
        |""",
    """package example
      |
      |class Test {
      |  def chained(inv: example.Inv[Int]): example.Inv[Int] =
      |    example.Inv.InvOps[java.lang.String](example.Inv.InvOps[Int](inv).andThen[java.lang.String]((_: Int).toString())).andThen[Int]((_: java.lang.String).length())
      |}
      |"""
  )

  private def doTest(code: String, expected: String): Unit = {
    val file = configureFromFileText(code.stripMargin)
    val cls = file.depthFirst().filterByType[ScTypeDefinition].find(_.name == "Test").get
    val actual = ClassPrinter.textOf(cls, isScala3 = true).linesIterator.map(_.stripTrailing()).mkString("\n")
    assertEquals(expected.stripMargin.trim, actual.trim)
  }
}
