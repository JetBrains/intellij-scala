package org.jetbrains.plugins.scala.lang.typeInference

import org.jetbrains.plugins.scala.extensions.PsiNamedElementExt
import org.jetbrains.plugins.scala.lang.typeInference.ArrayTypeConstructorInferenceTest.{FirstsDefinition, SortedSetHierarchy}
import org.jetbrains.plugins.scala.{LatestScalaVersions, ScalaVersion}

/**
 * A higher-kinded type parameter, which is inferred from an array, e.g. `F = Array` and `A = String` for `F[A]` and
 * `Array[String]`, see SCL-26625. The expected results are those of scalac 2.13.16, 3.3.7 and 3.8.4.
 */
abstract class ArrayTypeConstructorInferenceTest extends TypeInferenceTestBase {

  /** Checks the name of the implicit conversion of the selected expression, `none` if there is no conversion */
  protected def doConversionTest(text: String, expected: String): Unit = {
    val file       = configureFromFileText("dummy.scala", Some(text))
    val expression = findSelectedExpression(file)
    val actual     = expression.implicitElement().fold("none")(_.name)

    assertEqualsFailable(expected, actual)
  }

  def testSCL26625(): Unit = assertNoErrors(
    """object Repro {
      |
      |  def walk[F[_], A](pets: F[A]): F[A] = pets
      |
      |  val dogList = walk(List("Rex", "Fido"))
      |  val dogArray = walk(Array("Rex", "Fido"))
      |
      |  val listSize: Int = dogList.length
      |  val arraySize: Int = dogArray.length
      |}
      |""".stripMargin
  )

  def testArray(): Unit = doTest(
    s"""object Test {
       |  def walk[F[_], A](pets: F[A]): F[A] = pets
       |
       |  val r = ${START}walk(Array("Rex", "Fido"))$END
       |}
       |//Array[String]
       |""".stripMargin
  )

  def testArrayValue(): Unit = doTest(
    s"""object Test {
       |  def walk[F[_], A](pets: F[A]): F[A] = pets
       |
       |  val arr: Array[String] = Array("Rex", "Fido")
       |  val r = ${START}walk(arr)$END
       |}
       |//Array[String]
       |""".stripMargin
  )

  def testPrimitiveArray(): Unit = doTest(
    s"""object Test {
       |  def walk[F[_], A](pets: F[A]): F[A] = pets
       |
       |  val r = ${START}walk(Array(1, 2))$END
       |}
       |//Array[Int]
       |""".stripMargin
  )

  // An array is still compared with an array by its element type
  def testElementTypeOfArray(): Unit = doTest(
    s"""object Test {
       |  def first[A](xs: Array[A]): A = xs(0)
       |
       |  val r = ${START}first(Array("Rex", "Fido"))$END
       |}
       |//String
       |""".stripMargin
  )

  // The shape of `seqToModifier` in Laminar
  def testConversionOfArray(): Unit = doConversionTest(
    s"""import scala.language.implicitConversions
       |
       |object Test {
       |  trait Modifier
       |  trait Renderable[C[_]]
       |
       |  implicit val renderableArray: Renderable[Array] = new Renderable[Array] {}
       |  implicit def seqToModifier[A, C[_]](xs: C[A])(implicit asModifier: A => Modifier, r: Renderable[C]): Modifier =
       |    new Modifier {}
       |  implicit def stringToModifier(s: String): Modifier = new Modifier {}
       |
       |  val m: Modifier = ${START}Array("a", "b")$END
       |}
       |""".stripMargin,
    "seqToModifier"
  )

  // Neither compiler tuples a single argument, `F` and `A` are not inferred
  def testSingleArgumentNotTupled(): Unit = checkHasErrorAroundCaret(
    s"""object Test {
       |  def walk[F[_], A](pets: F[A]): F[A] = pets
       |
       |  class Foo
       |  val r = walk(${CARET}new Foo)
       |}
       |""".stripMargin
  )

  def testBoundedTypeConstructorOfArraySeq(): Unit = doTest(
    s"""object Test {
       |  $FirstsDefinition
       |
       |  val xs: scala.collection.mutable.ArraySeq.ofInt = null
       |  val r = ${START}firsts(xs)$END
       |}
       |//mutable.ArraySeq[Int]
       |""".stripMargin
  )
}

object ArrayTypeConstructorInferenceTest {

  /** A type constructor bounded by `IterableOps`, which `Array` doesn't conform to, see SCL-24986 */
  val FirstsDefinition: String =
    "def firsts[S[X] <: scala.collection.IterableOps[X, S, S[X]], A](xs: S[A]): S[A] = xs"

  /** The classes of dotty's i3965, the type constructors of which aren't instances of the self-referential bounds */
  val SortedSetHierarchy: String =
    """trait Iterable[+A] extends IterableOps[A, Iterable, Iterable[A]]
      |trait IterableOps[+A, +CCop[_], +C]
      |
      |trait SortedSet[A] extends Iterable[A] with SortedSetOps[A, SortedSet, SortedSet[A]]
      |
      |trait SortedSetOps[A, +CCss[X] <: SortedSet[X], +C <: SortedSetOps[A, CCss, C]]
      |
      |class TreeSet[A]
      |  extends SortedSet[A]
      |    with SortedSetOps[A, TreeSet, TreeSet[A]]
      |""".stripMargin
}

class ArrayTypeConstructorInferenceTest_Scala2 extends ArrayTypeConstructorInferenceTest {
  override protected def supportedIn(version: ScalaVersion): Boolean =
    version.isScala2
}

class ArrayTypeConstructorInferenceTest_Scala3 extends ArrayTypeConstructorInferenceTest {
  override protected def supportedIn(version: ScalaVersion): Boolean =
    version >= LatestScalaVersions.Scala_3_0

  // `S = Array` doesn't conform to the bound, so the argument is converted with `wrapIntArray`
  def testBoundedTypeConstructorOfArray(): Unit = doTest(
    s"""object Test {
       |  $FirstsDefinition
       |
       |  val r = ${START}firsts(Array(1, 2))$END
       |}
       |//mutable.ArraySeq[Int]
       |""".stripMargin
  )

  def testBoundedTypeConstructorOfConvertibleArgument(): Unit = doTest(
    s"""import scala.language.implicitConversions
       |
       |object Test {
       |  $FirstsDefinition
       |
       |  class Foo
       |  implicit def fooToList(f: Foo): List[Int] = Nil
       |
       |  val r = ${START}firsts(new Foo)$END
       |}
       |//List[Int]
       |""".stripMargin
  )

  // `S = Box` doesn't conform to the bound, and there is no conversion: Found: Box[Int], Required: S[A]
  def testBoundedTypeConstructorNotConforming(): Unit = checkHasErrorAroundCaret(
    s"""object Test {
       |  $FirstsDefinition
       |
       |  class Box[A]
       |  val r = firsts(${CARET}new Box[Int])
       |}
       |""".stripMargin
  )

  def testSCL24986(): Unit = assertNoErrors(
    """import scala.collection.IterableOps
      |
      |extension [T, S[X] <: IterableOps[X, S, S[X]]](seq: S[T]) { // see https://stackoverflow.com/a/64967985/16673
      |  def pairs: S[(T, T)] = seq.zip(seq.drop(1))
      |}
      |
      |type FuncRange = Array[String]
      |def f(r: FuncRange) = {
      |  r.pairs.map { (a, b) =>
      |    a.length + b.length
      |  }
      |}
      |""".stripMargin
  )

  private def pairsExtension: String =
    """extension [T, S[X] <: scala.collection.IterableOps[X, S, S[X]]](seq: S[T]) {
      |  def pairs: S[(T, T)] = seq.zip(seq.drop(1))
      |}
      |""".stripMargin

  def testExtensionOnArray(): Unit = doTest(
    s"""$pairsExtension
       |val array: Array[String] = Array[String]()
       |val r = ${START}array.pairs$END
       |//mutable.ArraySeq[(String, String)]
       |""".stripMargin
  )

  def testExtensionOnArrayAsMethod(): Unit = doTest(
    s"""$pairsExtension
       |val array: Array[String] = Array[String]()
       |val r = ${START}pairs(array)$END
       |//mutable.ArraySeq[(String, String)]
       |""".stripMargin
  )

  def testExtensionOnSeq(): Unit = doTest(
    s"""$pairsExtension
       |val r = ${START}Seq[String]().pairs$END
       |//Seq[(String, String)]
       |""".stripMargin
  )

  def testFunctionLiteralAfterExtensionOnArray(): Unit = doTest(
    s"""$pairsExtension
       |val array: Array[String] = Array[String]()
       |val r = ${START}array.pairs.map((a, b) => a.length + b.length)$END
       |//mutable.ArraySeq[Int]
       |""".stripMargin
  )

  def testImplicitClassOfArray(): Unit = doTest(
    s"""object Test {
       |  implicit class MySeqOps[T, S[X] <: scala.collection.IterableOps[X, S, S[X]]](private val seq: S[T]) extends AnyVal {
       |    def pairs2: S[(T, T)] = seq.zip(seq.drop(1))
       |  }
       |
       |  val array: Array[String] = Array[String]()
       |  val r = ${START}new MySeqOps(array).pairs2$END
       |}
       |//mutable.ArraySeq[(String, String)]
       |""".stripMargin
  )

  // Neither `TreeSet` nor `SortedSet` is an instance of `CCos[X] <: IterableOps[X, CCos, _]`, as their `CCop` is
  // `Iterable`, which is, as in the compiler
  def testSupertypeInstanceOfSelfReferentialBound(): Unit = doTest(
    s"""$SortedSetHierarchy
       |object Test {
       |  def optionSequence1[CCos[X] <: IterableOps[X, CCos, _], A](xs: CCos[Option[A]]): Option[CCos[A]] = ???
       |
       |  def test(xs2: TreeSet[Option[String]]) = ${START}optionSequence1(xs2)$END
       |}
       |//Option[Iterable[String]]
       |""".stripMargin
  )

  // The supertypes of an abstract type constructor are those of its bound, so `CCos = Iterable`, as in the compiler
  def testAbstractTypeConstructorWithSupertypeInstanceOfSelfReferentialBound(): Unit = doTest(
    s"""$SortedSetHierarchy
       |object Test {
       |  def optionSequence1[CCos[X] <: IterableOps[X, CCos, _], A](xs: CCos[Option[A]]): Option[CCos[A]] = ???
       |
       |  def test[CC[X] <: SortedSet[X] with SortedSetOps[X, CC, CC[X]], A](xs: CC[Option[A]]) = ${START}optionSequence1(xs)$END
       |}
       |//Option[Iterable[A]]
       |""".stripMargin
  )

  // The bounds are illegal, "illegal cyclic type reference", so `CCos` isn't inferred, but the supertypes of `F` and `G`,
  // those of their bounds, are tried only once
  def testAbstractTypeConstructorWithCyclicBounds(): Unit = doTest(
    s"""$SortedSetHierarchy
       |object Test {
       |  def optionSequence1[CCos[X] <: IterableOps[X, CCos, _], A](xs: CCos[Option[A]]): Option[CCos[A]] = ???
       |
       |  def test[F[X] <: G[X], G[X] <: F[X]](xs: F[Option[Int]]) = ${START}optionSequence1(xs)$END
       |}
       |//Option[Nothing]
       |""".stripMargin
  )

  // dotty's i3965: the second alternative is as specific as the first one, as its `CC` gives `CCos = Iterable`, see
  // above, but not vice versa, so it is chosen, `optionSequence1[TreeSet, String]`, as in the compiler
  def testOverloadsWithSelfReferentialBounds(): Unit = doTest(
    s"""$SortedSetHierarchy
       |class Test {
       |  def optionSequence1[CCos[X] <: IterableOps[X, CCos, _], A](xs: CCos[Option[A]]): Option[CCos[A]] = ???
       |  def optionSequence1[CC[X] <: SortedSet[X] with SortedSetOps[X, CC, CC[X]], A : Ordering](xs: CC[Option[A]]): Option[CC[A]] = ???
       |
       |  def test(xs2: TreeSet[Option[String]]) = ${START}optionSequence1(xs2)$END
       |}
       |//Option[TreeSet[String]]
       |""".stripMargin
  )

  // The extension method of a conversion, which applies to the result of another conversion
  def testImplicitClassMemberOfArray(): Unit = checkHasErrorAroundCaret(
    s"""object Test {
       |  implicit class MySeqOps[T, S[X] <: scala.collection.IterableOps[X, S, S[X]]](private val seq: S[T]) extends AnyVal {
       |    def pairs2: S[(T, T)] = seq.zip(seq.drop(1))
       |  }
       |
       |  val array: Array[String] = Array[String]()
       |  val r = array.${CARET}pairs2
       |}
       |""".stripMargin
  )
}

/**
 * The Scala 2 results, which the plugin doesn't reproduce: Scala 2 instantiates `S` to a type constructor, which
 * doesn't conform to its bound, and reports the inferred type arguments, which don't conform to the bounds, while
 * the plugin doesn't report them, see SCL-17121 and SCL-24986. Nor does it report an argument, from which `S` isn't
 * inferred at all, if the resolve result of the method has no problems, while the invocation has the type mismatch,
 * as the annotator reports the problems of the resolve result in Scala 2.
 * These tests pass, as long as the results differ, move a test to [[ArrayTypeConstructorInferenceTest_Scala2]], once
 * it fails.
 */
class ArrayTypeConstructorInferenceFailingTest_Scala2 extends TypeInferenceTestBase {
  override protected def supportedIn(version: ScalaVersion): Boolean =
    version.isScala2

  override protected def shouldPass: Boolean = false

  // Inferred type arguments [Array,Int] do not conform to method firsts's type parameter bounds
  def testBoundedTypeConstructorOfArray(): Unit = checkHasErrorAroundCaret(
    s"""object Test {
       |  $FirstsDefinition
       |
       |  val r = ${CARET}firsts(Array(1, 2))
       |}
       |""".stripMargin
  )

  // Scala 2 doesn't convert the argument: inferred type arguments [Any,Nothing] do not conform to the bounds
  def testBoundedTypeConstructorOfConvertibleArgument(): Unit = checkHasErrorAroundCaret(
    s"""import scala.language.implicitConversions
       |
       |object Test {
       |  $FirstsDefinition
       |
       |  class Foo
       |  implicit def fooToList(f: Foo): List[Int] = Nil
       |
       |  val r = firsts(${CARET}new Foo)
       |}
       |""".stripMargin
  )

  // Inferred type arguments [String,Array] do not conform to value <local MySeqOps>'s type parameter bounds
  def testImplicitClassOfArray(): Unit = checkHasErrorAroundCaret(
    s"""object Test {
       |  implicit class MySeqOps[T, S[X] <: scala.collection.IterableOps[X, S, S[X]]](private val seq: S[T]) extends AnyVal {
       |    def pairs2: S[(T, T)] = seq.zip(seq.drop(1))
       |  }
       |
       |  val array: Array[String] = Array[String]()
       |  val r = new ${CARET}MySeqOps(array).pairs2
       |}
       |""".stripMargin
  )

  // Inferred type arguments [Box,Int] do not conform to method firsts's type parameter bounds
  def testBoundedTypeConstructorNotConforming(): Unit = checkHasErrorAroundCaret(
    s"""object Test {
       |  $FirstsDefinition
       |
       |  class Box[A]
       |  val r = ${CARET}firsts(new Box[Int])
       |}
       |""".stripMargin
  )
}
