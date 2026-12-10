package org.jetbrains.plugins.scala.lang.typeInference

import org.jetbrains.plugins.scala.extensions.PsiNamedElementExt
import org.jetbrains.plugins.scala.{LatestScalaVersions, ScalaVersion}

/**
 * Candidates with a type parameter, the bound of which refers to another type parameter, e.g. `D <: Option[A]` in
 * `[D <: Option[A], A] (x: D)`, see SCL-26626. The expected results are those of scalac 2.13.16, 3.3.7 and 3.8.4.
 *
 * Scala 3 infers `A` from the bound, so such a candidate is applicable to an `Option[Int]`, and it is more specific
 * than `[A] (x: A)`. Scala 2 doesn't infer `A`, see [[DependentTypeParameterBoundFailingTest_Scala2]].
 */
abstract class DependentTypeParameterBoundTestBase extends TypeInferenceTestBase {

  /** Checks the name of the implicit conversion of the selected expression, `none` if there is no conversion */
  protected def doConversionTest(text: String, expected: String): Unit = {
    val file       = configureFromFileText("dummy.scala", Some(text))
    val expression = findSelectedExpression(file)
    val actual     = expression.implicitElement().fold("none")(_.name)

    assertEqualsFailable(expected, actual)
  }

  protected def optionConversions: String =
    s"""import scala.language.implicitConversions
       |
       |object Test {
       |  implicit def optionToString[D <: Option[A], A](x: D): String = "option"
       |  implicit def anyToString[A](x: A): String = "any"
       |
       |  val s: String = ${START}Option(1)$END
       |}
       |""".stripMargin

  // `Set` is invariant, so `Set[Gift[Int]]` is not a `Set[Box[Int]]`
  protected def setConversions: String =
    s"""import scala.language.implicitConversions
       |
       |object Test {
       |  class Box[A](val content: A)
       |  class Gift[A](content: A) extends Box[A](content)
       |  class Label(val text: String)
       |
       |  implicit def boxesToLabel[B <: Box[A], A](boxes: Set[B]): Label = new Label("boxes")
       |  implicit def setToLabel[A](items: Set[A]): Label = new Label("set")
       |
       |  val label: Label = ${START}Set(new Gift(1))$END
       |}
       |""".stripMargin

  protected def boundedConversions: String =
    s"""import scala.language.implicitConversions
       |
       |object Test {
       |  class Box[A]
       |  class Gift[A] extends Box[A]
       |
       |  implicit def giftsToString[G <: Gift[A], A](x: Set[G]): String = "gifts"
       |  implicit def boxesToString[B <: Box[A], A](x: Set[B]): String = "boxes"
       |
       |  val s: String = ${START}Set(new Gift[Int])$END
       |}
       |""".stripMargin

  /** To be followed by the expected type of the call */
  protected def overloads: String =
    s"""object Test {
       |  def f[D <: Option[A], A](x: D): Int = 1
       |  def f[A](x: A): String = ""
       |
       |  val r = ${START}f(Option(1))$END
       |}
       |""".stripMargin

  /** To be followed by the expected type of the call */
  protected def overloadsWithAny: String =
    s"""object Test {
       |  def f[D <: Option[A], A](x: D): Int = 1
       |  def f(x: Any): String = ""
       |
       |  val r = ${START}f(Option(1))$END
       |}
       |""".stripMargin

  /** To be followed by the expected type of the selection */
  protected def conversionsWithMember: String =
    s"""import scala.language.implicitConversions
       |
       |object Test {
       |  class X { def m: Int = 1 }
       |  class Y { def m: String = "" }
       |
       |  implicit def optionToX[D <: Option[A], A](x: D): X = new X
       |  implicit def anyToY[A](x: A): Y = new Y
       |
       |  val r = ${START}Option(1).m$END
       |}
       |""".stripMargin
}

/** The cases, in which Scala 2 and Scala 3 agree */
abstract class DependentTypeParameterBoundTest extends DependentTypeParameterBoundTestBase {

  // Scala 2 applies `anyToString`, Scala 3 `optionToString`
  def testSCL26626(): Unit = assertNoErrors(
    """import scala.language.implicitConversions
      |
      |object KeysRepro {
      |  implicit def optionToString[D <: Option[A], A](x: D): String = "option"
      |  implicit def anyToString[A](x: A): String = "any"
      |
      |  val s: String = Option(1)
      |}
      |""".stripMargin
  )

  // Scala 2 applies `setToLabel`, Scala 3 `boxesToLabel`
  def testSCL26626_InvariantType(): Unit = assertNoErrors(
    """import scala.language.implicitConversions
      |
      |object KeysRepro {
      |  class Box[A](val content: A)
      |  class Gift[A](content: A) extends Box[A](content)
      |
      |  class Label(val text: String)
      |
      |  // Set is invariant: Set[Gift[Int]] is not a Set[Box[Int]], hence `B <: Box[A]`
      |  implicit def boxesToLabel[B <: Box[A], A](boxes: Set[B]): Label = new Label(boxes.map(_.content).mkString(", "))
      |  implicit def setToLabel[A](items: Set[A]): Label = new Label(items.mkString(", "))
      |
      |  val label: Label = Set(new Gift(1))
      |}
      |""".stripMargin
  )

  def testConversionWithIndependentBound(): Unit = doConversionTest(
    s"""import scala.language.implicitConversions
       |
       |object Test {
       |  implicit def optionToString[D <: Option[Any]](x: D): String = "option"
       |  implicit def anyToString[A](x: A): String = "any"
       |
       |  val s: String = ${START}Option(1)$END
       |}
       |""".stripMargin,
    "optionToString"
  )

  // `[A] (x: A)` is not as specific, as an unbounded `A` is not a `Comparable[A]`
  def testConversionWithFBound(): Unit = doConversionTest(
    s"""import scala.language.implicitConversions
       |
       |object Test {
       |  implicit def comparableToInt[T <: Comparable[T]](x: T): Int = 1
       |  implicit def anyToInt[A](x: A): Int = 2
       |
       |  val str: String = "a"
       |  val i: Int = ${START}str$END
       |}
       |""".stripMargin,
    "comparableToInt"
  )

  // The second argument determines `A` in both versions
  def testOverloadWithDependentBoundAndArgument(): Unit = doTest(
    s"""object Test {
       |  def f[D <: Option[A], A](x: D, a: A): Int = 1
       |  def f[A](x: A, a: Any): String = ""
       |
       |  val one: Int = 1
       |  val r = ${START}f(Option(1), one)$END
       |}
       |//Int
       |""".stripMargin
  )

  // The bound doesn't hold for any `A`, so only `f(x: Any)` is applicable
  def testOverloadWithUnsatisfiableDependentBound(): Unit = doTest(
    s"""object Test {
       |  def f[D <: Option[A], A](x: D): Int = 1
       |  def f(x: Any): String = ""
       |
       |  val r = ${START}f(1)$END
       |}
       |//String
       |""".stripMargin
  )

  // Scala 2 infers `A` from a bound, which is exactly `A`
  def testBoundIsTypeParameter(): Unit = doTest(
    s"""object Test {
       |  def f[D <: A, A](x: D): A = x
       |
       |  val r = ${START}f(Option(1))$END
       |}
       |//Option[Int]
       |""".stripMargin
  )

  def testFBound(): Unit = doTest(
    s"""object Test {
       |  def f[T <: Comparable[T]](x: T): T = x
       |
       |  val str: String = "a"
       |  val r = ${START}f(str)$END
       |}
       |//String
       |""".stripMargin
  )

  // `A = Nothing` satisfies the bound, so the call compiles in Scala 2 as well
  def testDependentBoundSatisfiedByNothing(): Unit = assertNoErrors(
    """object Test {
      |  def f[D <: Option[A], A](x: D): String = "f"
      |
      |  f(None)
      |}
      |""".stripMargin
  )

  // In Scala 2 the expected type determines `A`, as it occurs invariantly in the result type
  def testDependentBoundAndExpectedType(): Unit = assertNoErrors(
    """object Test {
      |  def f[D <: Option[A], A](x: D): Set[A] = Set.empty
      |
      |  val r: Set[Int] = f(Option(1))
      |}
      |""".stripMargin
  )

  def testConversionWithDependentBoundAndExpectedType(): Unit = doConversionTest(
    s"""import scala.language.implicitConversions
       |
       |object Test {
       |  class Wrapper[A]
       |
       |  implicit def optionToWrapper[D <: Option[A], A](x: D): Wrapper[A] = new Wrapper[A]
       |
       |  val w: Wrapper[Int] = ${START}Option(1)$END
       |}
       |""".stripMargin,
    "optionToWrapper"
  )

  // The usual workaround in Scala 2: the implicit search determines `A`
  def testEvidenceInsteadOfDependentBound(): Unit = doTest(
    s"""object Test {
       |  def f[D, A](x: D)(implicit ev: D <:< Option[A]): A = ev(x).get
       |
       |  val r = ${START}f(Option(1))$END
       |}
       |//Int
       |""".stripMargin
  )
}

class DependentTypeParameterBoundTest_Scala2 extends DependentTypeParameterBoundTest {
  override protected def supportedIn(version: ScalaVersion): Boolean =
    version.isScala2
}

class DependentTypeParameterBoundTest_Scala3 extends DependentTypeParameterBoundTest {
  override protected def supportedIn(version: ScalaVersion): Boolean =
    version >= LatestScalaVersions.Scala_3_0

  def testConversionWithDependentBound(): Unit =
    doConversionTest(optionConversions, "optionToString")

  def testConversionWithDependentBoundInInvariantType(): Unit =
    doConversionTest(setConversions, "boxesToLabel")

  def testConversionsWithDependentBounds(): Unit =
    doConversionTest(boundedConversions, "giftsToString")

  def testOverloadWithDependentBound(): Unit =
    doTest(overloads + "//Int")

  // `f(x: Any)` is not as specific, as `Any` is not an `Option[?]`
  def testOverloadWithDependentBoundAndAny(): Unit =
    doTest(overloadsWithAny + "//Int")

  def testConversionWithDependentBoundForMember(): Unit =
    doTest(conversionsWithMember + "//Int")

  // `f(x: List[Int])` is as specific as the other one, with `A = Int`, but not the other way round
  def testMonomorphicOverloadAndDependentBound(): Unit = doTest(
    s"""object Test {
       |  def f[D <: Seq[A], A](x: D): Int = 1
       |  def f(x: List[Int]): String = ""
       |
       |  val r = ${START}f(Nil)$END
       |}
       |//String
       |""".stripMargin
  )
}

/**
 * The known limitations in both versions:
 *  - A literal type, which a type parameter is inferred to, isn't widened, before the bounds are checked, e.g. `T` is
 *    `"a"` rather than `String` for `f("a")` with `def f[T <: Comparable[T]](x: T)`, so that its bound
 *    `Comparable["a"]` doesn't hold. In the type inference, `Widening.widenInferred` checks the widened type against
 *    the bound `Comparable[T]`, which refers to the type parameter itself, rather than against `Comparable[String]`,
 *    so it keeps `"a"`. In the applicability check of `MethodResolveProcessor`, the bounds are checked with
 *    the solution, which isn't widened, e.g. `A = 1`, so `D <: Option[A]` is `Option[Int] <: Option[1]` for
 *    `f(Option(1), 1)`.
 *  - The type parameters, which are inferred against their bounds, aren't reported, see SCL-17121.
 *
 * These tests pass, as long as the results differ, move a test to [[DependentTypeParameterBoundTest]], once it fails.
 */
abstract class DependentTypeParameterBoundFailingTest extends DependentTypeParameterBoundTestBase {

  override protected def shouldPass: Boolean = false

  def testConversionWithFBoundForLiteral(): Unit = doConversionTest(
    s"""import scala.language.implicitConversions
       |
       |object Test {
       |  implicit def comparableToInt[T <: Comparable[T]](x: T): Int = 1
       |  implicit def anyToInt[A](x: A): Int = 2
       |
       |  val i: Int = ${START}"a"$END
       |}
       |""".stripMargin,
    "comparableToInt"
  )

  def testOverloadWithDependentBoundAndLiteralArgument(): Unit = doTest(
    s"""object Test {
       |  def f[D <: Option[A], A](x: D, a: A): Int = 1
       |  def f[A](x: A, a: Any): String = ""
       |
       |  val r = ${START}f(Option(1), 1)$END
       |}
       |//Int
       |""".stripMargin,
    failIfNoAnnotatorErrorsInFileIfTestIsSupposedToFail = false
  )

  def testFBoundForLiteral(): Unit = doTest(
    s"""object Test {
       |  def f[T <: Comparable[T]](x: T): T = x
       |
       |  val r = ${START}f("a")$END
       |}
       |//String
       |""".stripMargin,
    failIfNoAnnotatorErrorsInFileIfTestIsSupposedToFail = false
  )

  // The bound doesn't hold for any `A`, so the method isn't applicable, but the annotator doesn't report
  // the type parameters, which are inferred against their bounds, see SCL-17121
  def testUnsatisfiableDependentBound(): Unit = checkHasErrorAroundCaret(
    s"""object Test {
       |  def f[D <: Option[A], A](x: D): String = "f"
       |
       |  val r = ${CARET}f(1)
       |}
       |""".stripMargin
  )
}

class DependentTypeParameterBoundFailingTest_Scala3 extends DependentTypeParameterBoundFailingTest {
  override protected def supportedIn(version: ScalaVersion): Boolean =
    version >= LatestScalaVersions.Scala_3_0
}

/**
 * The Scala 2 results, which the plugin doesn't reproduce, as it infers a type parameter, which occurs only in the bound
 * of another type parameter, as Scala 3 does. scalac 2 doesn't infer it, e.g. `A` in `[D <: Option[A], A] (x: D)`:
 * it is instantiated to `Nothing`, unless the bound of another type parameter is exactly it, e.g. `D <: A`
 * (see `solveOne` in scalac's `TypeConstraints`), and then the bounds are checked (`checkBounds` in `Infer`).
 * So such a candidate is not applicable to an `Option[Int]`, and also not, if `A` occurs in the result type or in
 * the following argument clauses, unless the expected type determines it, see [[DependentTypeParameterBoundTest]].
 * The same goes for the comparison by specificity, e.g. `f(x: List[Int])` and `f[D <: Seq[A], A](x: D)` are ambiguous.
 *
 * These tests pass, as long as the results differ, move a test to [[DependentTypeParameterBoundTest_Scala2]], once it
 * fails.
 */
class DependentTypeParameterBoundFailingTest_Scala2 extends DependentTypeParameterBoundFailingTest {
  override protected def supportedIn(version: ScalaVersion): Boolean =
    version.isScala2

  def testConversionWithDependentBound(): Unit =
    doConversionTest(optionConversions, "anyToString")

  def testConversionWithDependentBoundInInvariantType(): Unit =
    doConversionTest(setConversions, "setToLabel")

  // Neither conversion is applicable: type mismatch
  def testConversionsWithDependentBounds(): Unit =
    doConversionTest(boundedConversions, "none")

  def testOverloadWithDependentBound(): Unit =
    doTest(overloads + "//String", failIfNoAnnotatorErrorsInFileIfTestIsSupposedToFail = false)

  def testOverloadWithDependentBoundAndAny(): Unit =
    doTest(overloadsWithAny + "//String", failIfNoAnnotatorErrorsInFileIfTestIsSupposedToFail = false)

  def testConversionWithDependentBoundForMember(): Unit =
    doTest(conversionsWithMember + "//String", failIfNoAnnotatorErrorsInFileIfTestIsSupposedToFail = false)

  // Ambiguous reference to overloaded definition
  def testMonomorphicOverloadAndDependentBound(): Unit = checkHasErrorAroundCaret(
    s"""object Test {
       |  def f[D <: Seq[A], A](x: D): Int = 1
       |  def f(x: List[Int]): String = ""
       |
       |  val r = ${CARET}f(Nil)
       |}
       |""".stripMargin
  )

  // The tests below expect the error "inferred type arguments [Option[Int],Nothing] do not conform to method f's type
  // parameter bounds [D <: Option[A],A]" or, for a conversion, a type mismatch

  def testConversionWithDependentBoundAlone(): Unit = checkHasErrorAroundCaret(
    s"""import scala.language.implicitConversions
       |
       |object Test {
       |  implicit def optionToString[D <: Option[A], A](x: D): String = "option"
       |
       |  val s: String = ${CARET}Option(1)
       |}
       |""".stripMargin
  )

  def testDependentBound(): Unit = checkHasErrorAroundCaret(
    s"""object Test {
       |  def f[D <: Option[A], A](x: D): String = "f"
       |
       |  val r = ${CARET}f(Option(1))
       |}
       |""".stripMargin
  )

  def testDependentBoundOfFollowingTypeParameter(): Unit = checkHasErrorAroundCaret(
    s"""object Test {
       |  def f[A, D <: Option[A]](x: D): String = "f"
       |
       |  val r = ${CARET}f(Option(1))
       |}
       |""".stripMargin
  )

  // The expected type doesn't determine `A`, as it occurs covariantly in the result type
  def testDependentBoundAndCovariantResultType(): Unit = checkHasErrorAroundCaret(
    s"""object Test {
       |  def f[D <: Option[A], A](x: D): List[A] = Nil
       |
       |  val r: List[Int] = ${CARET}f(Option(1))
       |}
       |""".stripMargin
  )

  def testDependentBoundAndResultTypeWithoutExpectedType(): Unit = checkHasErrorAroundCaret(
    s"""object Test {
       |  def f[D <: Option[A], A](x: D): List[A] = Nil
       |
       |  val r = ${CARET}f(Option(1))
       |}
       |""".stripMargin
  )

  def testDependentBoundAndInvariantResultTypeWithoutExpectedType(): Unit = checkHasErrorAroundCaret(
    s"""object Test {
       |  def f[D <: Option[A], A](x: D): Set[A] = Set.empty
       |
       |  val r = ${CARET}f(Option(1))
       |}
       |""".stripMargin
  )

  def testDependentBoundAndEvidence(): Unit = checkHasErrorAroundCaret(
    s"""object Test {
       |  def f[D <: Option[A], A](x: D)(implicit ev: D <:< Option[A]): A = ev(x).get
       |
       |  val r = ${CARET}f(Option(1))
       |}
       |""".stripMargin
  )

  // Scala 2 instantiates the type parameters after each argument clause
  def testDependentBoundAndFollowingClause(): Unit = checkHasErrorAroundCaret(
    s"""object Test {
       |  def f[D <: Option[A], A](x: D)(y: A): A = y
       |
       |  val r = ${CARET}f(Option(1))(2)
       |}
       |""".stripMargin
  )
}
