package org.jetbrains.plugins.scala.lang.typeInference

import org.jetbrains.plugins.scala.extensions.PsiNamedElementExt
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
}

class ArrayTypeConstructorInferenceTest_Scala2 extends ArrayTypeConstructorInferenceTest {
  override protected def supportedIn(version: ScalaVersion): Boolean =
    version.isScala2
}

class ArrayTypeConstructorInferenceTest_Scala3 extends ArrayTypeConstructorInferenceTest {
  override protected def supportedIn(version: ScalaVersion): Boolean =
    version >= LatestScalaVersions.Scala_3_0
}

/**
 * A type constructor, which is inferred as `Array`, though `Array` doesn't conform to its bound, see SCL-24986.
 * These tests pass, as long as the results differ, move a test to [[ArrayTypeConstructorInferenceTest_Scala2]] or
 * [[ArrayTypeConstructorInferenceTest_Scala3]], once it fails.
 */
class ArrayTypeConstructorInferenceFailingTest_Scala2 extends TypeInferenceTestBase {
  override protected def supportedIn(version: ScalaVersion): Boolean =
    version.isScala2

  override protected def shouldPass: Boolean = false

  // Inferred type arguments [Array,Int] do not conform to method firsts's type parameter bounds
  def testBoundedTypeConstructorOfArray(): Unit = checkHasErrorAroundCaret(
    s"""object Test {
       |  def firsts[S[X] <: scala.collection.IterableOps[X, S, S[X]], A](xs: S[A]): S[A] = xs
       |
       |  val r = ${CARET}firsts(Array(1, 2))
       |}
       |""".stripMargin
  )
}

class ArrayTypeConstructorInferenceFailingTest_Scala3 extends TypeInferenceTestBase {
  override protected def supportedIn(version: ScalaVersion): Boolean =
    version >= LatestScalaVersions.Scala_3_0

  override protected def shouldPass: Boolean = false

  // `S = Array` doesn't conform to the bound, so the compiler converts the argument with `wrapIntArray`
  def testBoundedTypeConstructorOfArray(): Unit = doTest(
    s"""object Test {
       |  def firsts[S[X] <: scala.collection.IterableOps[X, S, S[X]], A](xs: S[A]): S[A] = xs
       |
       |  val r = ${START}firsts(Array(1, 2))$END
       |}
       |//ArraySeq[Int]
       |""".stripMargin,
    failIfNoAnnotatorErrorsInFileIfTestIsSupposedToFail = false
  )
}
