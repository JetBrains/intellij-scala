package org.jetbrains.plugins.scala.lang.typeInference

import org.jetbrains.plugins.scala.lang.psi.impl.ScalaPsiElementFactory
import org.jetbrains.plugins.scala.lang.psi.types.{Context, ScTypeExt, TypePresentationContext}
import org.jetbrains.plugins.scala.{LatestScalaVersions, ScalaVersion}
import org.junit.Assert.{assertFalse, assertTrue, fail}

abstract class DeferredTypeParameterInstantiationTestBase extends TypeInferenceTestBase {

  /**
   * Checks the type of the selected expression up to equivalence, since the order of the components of an inferred
   * union type is arbitrary.
   */
  protected def doEquivalenceTest(text: String, expectedTypeText: String): Unit = {
    val file       = configureFromFileText("dummy.scala", Some(text))
    val expression = findSelectedExpression(file)

    implicit val context: Context              = Context(expression)
    implicit val tpc: TypePresentationContext = TypePresentationContext(expression)

    val actual   = expression.`type`().getOrElse(fail(s"No type inferred for ${expression.getText}").asInstanceOf[Nothing])
    val expected = ScalaPsiElementFactory.createTypeFromText(expectedTypeText, expression, null).get

    if (shouldPass) assertTrue(s"Expected: $expectedTypeText, actual: ${actual.presentableText}", actual.equiv(expected))
    else            assertFalse(failingPassed, actual.equiv(expected))
  }

  protected val prelude: String =
    """
      |trait Foo[A]
      |class Co[+A]
      |class Contra[-A]
      |def foo[A](a: A)(b: A): A = a
      |val opt: Option[Int] = Some(1)
      |val lst: List[Int] = List(1, 2)
      |""".stripMargin

  protected val anyDSLPrelude: String =
    """
      |trait CDSL[+H]
      |class Foo
      |object Foo { implicit val anyDSL: CDSL[Any] = new CDSL[Any] {} }
      |""".stripMargin
}

/**
 * In Scala 3 the type parameters of a method are not instantiated after each argument clause, as in Scala 2,
 * the constraints from all clauses are accumulated instead, e.g. `A` is `Int | String` in
 * `def foo[A](a: A)(b: A): A; foo(1)("")`. A type parameter is instantiated earlier only
 *  - when a function literal with a missing parameter type is typed against a parameter type that refers to it,
 *  - before an implicit search for a using clause, which refers to it, if the preceding argument clauses constrain it.
 */
class Scala3DeferredTypeParameterInstantiationTest extends DeferredTypeParameterInstantiationTestBase {
  override protected def supportedIn(version: ScalaVersion): Boolean =
    version >= LatestScalaVersions.Scala_3_0

  def testTwoClauses(): Unit = doEquivalenceTest(
    prelude +
      s"""
         |${START}foo(1)("")$END
         |""".stripMargin,
    "Int | String"
  )

  def testTwoClausesHighlighting(): Unit = checkTextHasNoErrors(
    prelude +
      """
        |val r: Int | String = foo(1)("")
        |""".stripMargin
  )

  def testThreeClauses(): Unit = doEquivalenceTest(
    s"""
       |def foo[A](a: A)(b: A)(c: A): A = a
       |${START}foo(1)("")(1.0)$END
       |""".stripMargin,
    "Int | String | Double"
  )

  def testInvariantConstraintInPreviousClause(): Unit = assertErrorsText(
    prelude +
      """
        |def bar[A](f: Foo[A])(a: A): A = a
        |bar(new Foo[Int] {})("")
        |""".stripMargin,
    """Error("",Type mismatch, expected: Int, actual: String)"""
  )

  def testInvariantConstraintInPreviousClauseConforms(): Unit = doTest(
    prelude +
      s"""
         |def bar[A](f: Foo[A])(a: A): A = a
         |${START}bar(new Foo[CharSequence] {})("")$END
         |//CharSequence
         |""".stripMargin
  )

  def testInvariantConstraintInPreviousClauseNumericWidening(): Unit = doTest(
    prelude +
      s"""
         |def bar[A](f: Foo[A])(a: A): A = a
         |${START}bar(new Foo[Long] {})(1)$END
         |//Long
         |""".stripMargin
  )

  def testUpperBoundFromPreviousClause(): Unit = doTest(
    prelude +
      s"""
         |def bar[A](c: Contra[A])(a: A): A = a
         |${START}bar(new Contra[Any])(1)$END
         |//Int
         |""".stripMargin
  )

  def testUpperBoundFromPreviousClauseNarrowed(): Unit = doTest(
    prelude +
      s"""
         |def bar[A](c: Contra[A])(a: A): A = a
         |${START}bar(new Contra[CharSequence])("")$END
         |//String
         |""".stripMargin
  )

  def testUpperBoundFromPreviousClauseViolated(): Unit = assertErrorsText(
    prelude +
      """
        |def bar[A](c: Contra[A])(a: A): A = a
        |bar(new Contra[Int])("")
        |""".stripMargin,
    """Error("",Type mismatch, expected: Int, actual: String)"""
  )

  // an argument is checked against the constraints of the arguments before it in the same clause,
  // the argument, which contradicts them, is reported
  def testUpperBoundFromPreviousArgument(): Unit = doTest(
    prelude +
      s"""
         |def bar[A](c: Contra[A], a: A): A = a
         |${START}bar(new Contra[CharSequence], "")$END
         |//String
         |""".stripMargin
  )

  def testUpperBoundFromPreviousArgumentViolated(): Unit = assertErrorsText(
    prelude +
      """
        |def bar[A](c: Contra[A], a: A): A = a
        |bar(new Contra[Int], "")
        |""".stripMargin,
    """Error("",Type mismatch, expected: Int, actual: String)"""
  )

  def testLowerBoundFromPreviousArgumentViolated(): Unit = assertErrorsText(
    prelude +
      """
        |def bar[A](a: A, c: Contra[A]): A = a
        |bar("", new Contra[Int])
        |""".stripMargin,
    """Error(new Contra[Int],Type mismatch, expected: Contra[String], actual: Contra[Int])"""
  )

  def testInvariantConstraintInPreviousArgumentViolated(): Unit = assertErrorsText(
    """
      |class Inv[A]
      |def bar[A](f: Inv[A], g: Inv[A]): A = ???
      |bar(new Inv[Int], new Inv[String])
      |""".stripMargin,
    """Error(new Inv[String],Type mismatch, expected: Inv[Int], actual: Inv[String])"""
  )

  // `1.0` conforms to the declared bound `AnyVal`, only the constraint of the previous argument is contradicted
  def testUpperBoundFromPreviousArgumentViolatedWithDeclaredBound(): Unit = assertErrorsText(
    prelude +
      """
        |def bar[A <: AnyVal](c: Contra[A], a: A): A = a
        |bar(new Contra[Int], 1.0)
        |""".stripMargin,
    """Error(1.0,Type mismatch, expected: Int, actual: Double)"""
  )

  // the arguments of every clause are checked against the bounds of the type parameters
  def testDeclaredUpperBoundViolated(): Unit = assertErrorsText(
    """
      |def bar[A <: Int](a: A): A = a
      |bar("")
      |""".stripMargin,
    """Error("",Type mismatch, expected: Int, actual: String)"""
  )

  def testUpperBoundFromExpectedTypeViolated(): Unit = assertErrorsText(
    """
      |def bar[A](a: A): A = a
      |val r: Int = bar("")
      |""".stripMargin,
    """Error("",Type mismatch, expected: Int, actual: String)"""
  )

  // the argument is reported for a sugared `apply` call as well, see `funAndProblemsFor` in ScMethodInvocationAnnotator
  def testUpperBoundFromExpectedTypeViolatedForApply(): Unit = assertErrorsText(
    """
      |val r: List[Int] = List("")
      |""".stripMargin,
    """Error("",Type mismatch, expected: Int, actual: String)"""
  )

  def testUpperBoundFromExpectedTypeViolatedForApplyOfObject(): Unit = assertErrorsText(
    """
      |class Box[+T](t: T)
      |object O { def apply[A](a: A): Box[A] = new Box(a) }
      |val r: Box[Int] = O("")
      |""".stripMargin,
    """Error("",Type mismatch, expected: Int, actual: String)"""
  )

  def testUpperBoundFromParameterTypeViolatedForApply(): Unit = assertErrorsText(
    """
      |def f(a: List[Int]): Unit = ()
      |f(List(""))
      |""".stripMargin,
    """Error("",Type mismatch, expected: Int, actual: String)"""
  )

  // the invocation isn't typed again without the expected type, which only the argument contradicts, although its
  // result could be converted to the expected type then, unlike when the result type can't conform to the expected
  // type, see testExpectedTypeDisregardedForResultConversion
  def testUpperBoundFromExpectedTypeViolatedWithResultConversion(): Unit = assertErrorsText(
    """
      |import scala.language.implicitConversions
      |class Box[+T](t: T)
      |def bar[A](a: A): Box[A] = new Box(a)
      |given Conversion[Box[String], Box[Int]] = _ => new Box(1)
      |val r: Box[Int] = bar("")
      |""".stripMargin,
    """Error("",Type mismatch, expected: Int, actual: String)"""
  )

  // the expected type is disregarded, when the result type can't conform to it, here because of `B >: Int`,
  // so that the result is converted to it instead
  def testExpectedTypeDisregardedForResultConversion(): Unit = checkTextHasNoErrors(
    """
      |import scala.language.implicitConversions
      |class Meters(val v: Int)
      |given Conversion[Int, Meters] = new Meters(_)
      |val g: Meters = Option(1).getOrElse(???)
      |""".stripMargin
  )

  // as above, with `A >: Int` from the preceding argument clause
  def testExpectedTypeDisregardedForResultConversionAfterPreviousClause(): Unit = checkTextHasNoErrors(
    """
      |import scala.language.implicitConversions
      |class Meters(val v: Int)
      |given Conversion[Int, Meters] = new Meters(_)
      |def foo[A](a: A)(b: A): A = a
      |val m: Meters = foo(1)(2)
      |""".stripMargin
  )

  // the disregarded expected type doesn't affect the arguments either, `n` isn't converted to `Meters`
  def testExpectedTypeDisregardedForArguments(): Unit = doTest(
    s"""
       |import scala.language.implicitConversions
       |class Meters(val v: Int)
       |given Conversion[Int, Meters] = new Meters(_)
       |val n: Int = 2
       |val g: Meters = Option(1).getOrElse(${START}n$END)
       |//Int
       |""".stripMargin
  )

  def testExpectedTypeDisregardedForArgumentsHighlighting(): Unit = checkTextHasNoErrors(
    """
      |import scala.language.implicitConversions
      |class Meters(val v: Int)
      |given Conversion[Int, Meters] = new Meters(_)
      |val g: Meters = Option(1).getOrElse(2)
      |""".stripMargin
  )

  // only the last argument clause is constrained by the expected type, `A >: String` from the first one contradicts it
  def testExpectedTypeDisregardedAfterContradictingPreviousClause(): Unit = assertErrorsText(
    """
      |def foo[A](a: A)(b: A): A = a
      |val r: Int = foo("")(1)
      |""".stripMargin,
    """Error(foo("")(1),Expression of type Int | String doesn't conform to expected type Int)"""
  )

  // the implicit arguments are searched for with the result type constrained by the expected type, the invocation
  // isn't typed again without the expected type, when the search fails
  def testImplicitSearchWithExpectedType(): Unit = assertErrorsText(
    """
      |import scala.language.implicitConversions
      |class Meters(val v: Int)
      |given Conversion[Int, Meters] = new Meters(_)
      |trait TC[A]
      |given TC[Int] = new TC[Int] {}
      |def make[A](x: Int)(using tc: TC[A]): A = ???
      |val m: Meters = make(1)
      |""".stripMargin,
    """Error(make(1),No implicit arguments of type: TC[Meters])"""
  )

  def testCovariantFromPreviousClause(): Unit = doEquivalenceTest(
    prelude +
      s"""
         |def bar[A](c: Co[A])(a: A): A = a
         |${START}bar(new Co[Int])("")$END
         |""".stripMargin,
    "Int | String"
  )

  def testArgumentDependingOnTypeParameter(): Unit = doEquivalenceTest(
    s"""
       |def foo[A](a: A)(b: List[A]): A = a
       |${START}foo(1)(List(""))$END
       |""".stripMargin,
    "Int | String"
  )

  def testDefaultArgument(): Unit = doEquivalenceTest(
    s"""
       |def foo[A](a: A)(b: A = "x"): A = a
       |${START}foo(1)()$END
       |""".stripMargin,
    "Int | String"
  )

  def testConstructor(): Unit = doEquivalenceTest(
    s"""
       |class C[A](a: A)(b: A)
       |${START}new C(1)("")$END
       |""".stripMargin,
    "C[Int | String]"
  )

  def testExtension(): Unit = doEquivalenceTest(
    s"""
       |extension [A](a: A) def ext(b: A): A = a
       |${START}1.ext("")$END
       |""".stripMargin,
    "Int | String"
  )

  def testExtensionHighlighting(): Unit = checkTextHasNoErrors(
    """
      |extension [A](a: A) def ext(b: A): A = a
      |extension [A](a: A) def ===(b: A): Boolean = true
      |val r1: Int | String = 1.ext("")
      |val r2 = 1 === ""
      |""".stripMargin
  )

  // the type parameters of an extension, which the receiver constrains, are type parameters of the reference to
  // the extension method, with the bounds narrowed by the receiver

  def testExtensionWithoutArguments(): Unit = doTest(
    s"""
       |extension [A](a: A) def twice: List[A] = List(a, a)
       |${START}1.twice$END
       |//List[Int]
       |""".stripMargin
  )

  def testExtensionEtaExpansion(): Unit = doTest(
    s"""
       |extension [A](a: A) def ext(b: A): A = a
       |val f = ${START}1.ext$END
       |//Int => Int
       |""".stripMargin
  )

  def testExtensionExplicitTypeArguments(): Unit = doTest(
    s"""
       |extension [A](a: A) def pair[B](b: B): (A, B) = (a, b)
       |${START}1.pair[String]("")$END
       |//(Int, String)
       |""".stripMargin
  )

  def testExtensionExplicitTypeArgumentsDeferred(): Unit = doEquivalenceTest(
    s"""
       |extension [A](a: A) def both[B](b: B, c: A): (A, B) = (a, b)
       |${START}1.both[String]("", "")$END
       |""".stripMargin,
    "(Int | String, String)"
  )

  def testExtensionUpperBoundFromReceiverViolated(): Unit = assertErrorsText(
    prelude +
      """
        |extension [A](c: Contra[A]) def put(a: A): A = a
        |new Contra[Int].put("")
        |""".stripMargin,
    """Error("",Type mismatch, expected: Int, actual: String)"""
  )

  // a higher-kinded type parameter is constrained by the receiver, as any other one, `F` is the lub of `List` and
  // `Vector` here
  def testExtensionHigherKindedTypeParameter(): Unit = checkTextHasNoErrors(
    """
      |extension [F[_], A](fa: F[A]) def combine(fb: F[A]): F[A] = fa
      |val r1: Seq[Int]          = List(1).combine(Vector(2))
      |val r2: Seq[Int | String] = List(1).combine(Vector(""))
      |""".stripMargin
  )

  def testExtensionHigherKindedTypeParameterFromExpectedType(): Unit = assertErrorsText(
    """
      |extension [F[_], A](fa: F[A]) def combine(fb: F[A]): F[A] = fa
      |val r: List[Int] = List(1).combine(Vector(2))
      |""".stripMargin,
    """Error(Vector(2),Type mismatch, expected: List[Int], actual: Vector[Int])"""
  )

  def testHigherKindedTypeParameter(): Unit = checkTextHasNoErrors(
    """
      |def combine[F[_], A](fa: F[A])(fb: F[A]): F[A] = fa
      |val r1: Seq[Int]          = combine(List(1))(Vector(2))
      |val r2: Seq[Int | String] = combine(List(1))(Vector(""))
      |""".stripMargin
  )

  // the arguments of a higher-kinded type parameter are compared with the variances of the type constructor it is
  // bound to, rather than with its own, e.g. `List[Int] <: F[A]` only gives `A >: Int`, since `List` is covariant
  def testHigherKindedTypeParameterArgumentsCovariant(): Unit = checkTextHasNoErrors(
    """
      |def c1[F[_], A](fa: F[A], fb: F[A]): F[A] = fa
      |val r: Seq[Int | String] = c1(List(1), Vector(""))
      |""".stripMargin
  )

  def testHigherKindedTypeParameterArgumentsInvariant(): Unit = assertErrorsText(
    """
      |class Inv[A]
      |def c1[F[_], A](fa: F[A], fb: F[A]): F[A] = fa
      |val e = c1(new Inv[Int], new Inv[String])
      |""".stripMargin,
    """Error(new Inv[String],Type mismatch, expected: Inv[Int], actual: Inv[String])"""
  )

  def testExtensionFunctionLiteralParameterType(): Unit = doTest(
    s"""
       |extension [A](a: A) def ext(f: A => Int): Int = 1
       |1.ext(x => ${START}x$END + 1)
       |//Int
       |""".stripMargin
  )

  def testExtensionFunctionLiteralInstantiates(): Unit = assertErrorsText(
    """
      |extension [A](a: A) def ext(f: A => Int)(b: A): A = a
      |1.ext(x => 1)("")
      |""".stripMargin,
    """Error("",Type mismatch, expected: Int, actual: String)"""
  )

  // The uninstantiated type parameters of a qualifier are type parameters of the selected member, the bounds of the
  // type parameters of the member, which refer to them, are kept, e.g. `A >: T`, which the receiver `get` narrows the
  // type parameter of the extension to, so that `A` is instantiated to `S`, which the expected type instantiates `T` to

  private val statePrelude =
    """
      |class State[S, +A]
      |extension [S, A](st: State[S, A]) def flatMap[B](f: A => State[S, B]): State[S, B] = ???
      |def get[T]: State[T, T] = ???
      |def set[S](s: S): State[S, Unit] = ???
      |""".stripMargin

  def testExtensionTypeParameterBoundedByQualifierTypeParameter(): Unit = doTest(
    statePrelude +
      s"""
         |def modify[S](f: S => S): State[S, Unit] = get.flatMap(s => set(f(${START}s$END)))
         |//S
         |""".stripMargin
  )

  def testExtensionTypeParameterBoundedByQualifierTypeParameterHighlighting(): Unit = checkTextHasNoErrors(
    statePrelude +
      """
        |def modify[S](f: S => S): State[S, Unit] = get.flatMap(s => set(f(s)))
        |""".stripMargin
  )

  // the bound `V1 >: V` of `+` refers to the type parameter `V` of the qualifier `new HashMap`
  def testMemberTypeParameterBoundedByQualifierTypeParameter(): Unit = doTest(
    s"""
       |import scala.collection.immutable.HashMap
       |${START}new HashMap + (1 -> 2)$END
       |//HashMap[Int, Int]
       |""".stripMargin
  )

  def testMemberTypeParameterBoundedByQualifierTypeParameterUpdated(): Unit = doTest(
    s"""
       |import scala.collection.immutable.HashMap
       |${START}(new HashMap).updated(1, "a")$END
       |//HashMap[Int, String]
       |""".stripMargin
  )

  // The receiver of an extension method constrains the uninstantiated type parameters of the qualifier as well,
  // e.g. `T >: String`, `accept[String | Int](fresh[String])(42)`

  private val entryPrelude =
    """
      |class Entry[-K, +V]
      |extension [V](entry: Entry[String, V]) def accept(value: V): V = value
      |def fresh[T]: Entry[T, T] = ???
      |""".stripMargin

  def testExtensionReceiverTypeParameterFromMemberArgumentHighlighting(): Unit = checkTextHasNoErrors(
    entryPrelude +
      """
        |val inferred: String | Int = fresh.accept(42)
        |""".stripMargin
  )

  private val boxPrelude =
    """
      |class Box[A]
      |extension (b: Box[Nothing]) def nothingExt: Int = 1
      |extension [A](b: Box[A]) def put(a: A): A = a
      |def fresh[A]: Box[A] = ???
      |""".stripMargin

  // `nothingExt(fresh[Nothing])`
  def testExtensionReceiverInstantiatesQualifierTypeParameter(): Unit = checkTextHasNoErrors(
    boxPrelude +
      """
        |val r: Int = fresh.nothingExt
        |""".stripMargin
  )

  // `put[Int](fresh[Int])(1)`
  def testMemberArgumentInstantiatesQualifierTypeParameter(): Unit = doTest(
    boxPrelude +
      s"""
         |${START}fresh.put(1)$END
         |//Int
         |""".stripMargin
  )

  // The receiver bounds the type parameter of the extension by a type, which contains the one of the qualifier,
  // `V = List[T]`, which stays uninstantiated for the following selection, see `candidateConstraints`
  // in `ImplicitCollector`
  private val nestedBoxPrelude =
    """
      |class Box[A] { def put(a: A): A = a }
      |extension [V](b: Box[V]) def self: Box[V] = b
      |def fresh[T >: Int]: Box[List[T]] = ???
      |""".stripMargin

  // `self[List[Int | String]](fresh[Int | String]).put(List(""))`
  def testExtensionReceiverBoundContainingQualifierTypeParameter(): Unit = doEquivalenceTest(
    nestedBoxPrelude +
      s"""
         |${START}fresh.self.put(List(""))$END
         |""".stripMargin,
    "List[Int | String]"
  )

  def testExtensionReceiverBoundContainingQualifierTypeParameterHighlighting(): Unit = checkTextHasNoErrors(
    nestedBoxPrelude +
      """
        |fresh.self.put(List(""))
        |""".stripMargin
  )

  // The type parameters of an implicit conversion of the qualifier, which occur non-variantly in its result type,
  // aren't instantiated before the member is selected either, with the bounds narrowed by the qualifier, so that
  // the arguments of the member constrain them, while the others are instantiated

  // `RichList[Int | Double](List(1)).first(2.0)`
  def testImplicitConversionTypeParameterNarrowedByReceiver(): Unit = doEquivalenceTest(
    s"""
       |implicit class RichList[A <: AnyVal](l: List[A]) { def first(d: A): A = d }
       |${START}List(1).first(2.0)$END
       |""".stripMargin,
    "Int | Double"
  )

  private val sinkPrelude =
    """
      |class Sink[-A]
      |class Inv[A] { def put(a: A): A = a }
      |def s: Sink[Int] = new Sink[Int]
      |""".stripMargin

  // the receiver narrows `T` to `T <: Int`, which `""` contradicts, `conv[Int](s).put("")`
  def testImplicitConversionTypeParameterNarrowedByReceiverViolated(): Unit = assertErrorsText(
    sinkPrelude +
      """
        |implicit def conv[T](x: Sink[T]): Inv[T] = new Inv[T]
        |def r = s.put("")
        |""".stripMargin,
    """Error("",Type mismatch, expected: Int, actual: String)"""
  )

  // The conversions are equally specific, so the compiler searches for them again with the arguments of the member,
  // which only one of them is applicable to, as the receiver narrows `T` to `T <: Int`,
  // `conv2[Int](s).put("")` and `conv1[Int](s).put(1)`
  def testImplicitConversionChosenByTypeParameterNarrowedByReceiver(): Unit = checkTextHasNoErrors(
    sinkPrelude +
      """
        |class Strs { def put(a: String): String = a }
        |implicit def conv1[T](x: Sink[T]): Inv[T] = new Inv[T]
        |implicit def conv2[T](x: Sink[T]): Strs = new Strs
        |val r1: String = s.put("")
        |val r2: Int = s.put(1)
        |""".stripMargin
  )

  // `toInvOps[String](new Ctx()).take("s")`
  def testImplicitConversionInvariantTypeParameterFromMemberArgument(): Unit = doTest(
    s"""
       |class Ctx
       |class InvOps[R](c: Ctx) { def take(r: R): R = r }
       |implicit def toInvOps[R >: Null](c: Ctx): InvOps[R] = new InvOps[R](c)
       |${START}Ctx().take("s")$END
       |//String
       |""".stripMargin
  )

  // the bound `R >: Null` instantiates `R` before the member is selected, so that the argument of the member doesn't
  // constrain it, `toCovOps[Null](new Ctx()).first(List(""))`, which is a type mismatch for `""`
  def testImplicitConversionCovariantTypeParameterNotFromMemberArgument(): Unit = doEquivalenceTest(
    s"""
       |class Ctx
       |class CovOps[+R] { def first(xs: List[R]): R = ??? }
       |implicit def toCovOps[R >: Null](c: Ctx): CovOps[R] = new CovOps[R]
       |${START}Ctx().first(List(""))$END
       |""".stripMargin,
    "Null"
  )

  // `toCovOps[Null](new Ctx()).first(Nil)`
  def testImplicitConversionCovariantTypeParameterInstantiated(): Unit = doTest(
    s"""
       |class Ctx
       |class CovOps[+R](c: Ctx) { def first(xs: List[Any]): R = ??? }
       |implicit def toCovOps[R >: Null](c: Ctx): CovOps[R] = new CovOps[R](c)
       |${START}Ctx().first(Nil)$END
       |//Null
       |""".stripMargin
  )

  // `T` occurs contravariantly in the result type `RefOps[T]`, so it's instantiated from above, as `interpolateTypeVars`
  // instantiates it, though it occurs covariantly in the parameter type `Ref[T]` as well, `RefOps[T](r).!(t)`

  private val contravariantConversionPrelude =
    """
      |class Ref[-T]
      |object Ref {
      |  implicit class RefOps[-T](val ref: Ref[T]) { def !(msg: T): Unit = () }
      |}
      |""".stripMargin

  def testImplicitConversionContravariantTypeParameterInstantiated(): Unit = checkTextHasNoErrors(
    contravariantConversionPrelude +
      """
        |def send[T](r: Ref[T], t: T) = r ! t
        |""".stripMargin
  )

  // `RefOps[Int](r).!("")`
  def testImplicitConversionContravariantTypeParameterInstantiatedViolated(): Unit = assertErrorsText(
    contravariantConversionPrelude +
      """
        |def send(r: Ref[Int]) = r ! ""
        |""".stripMargin,
    """Error("",Type mismatch, expected: Int, actual: String)"""
  )

  // A conversion with a using clause keeps such type parameters uninstantiated as well, except for those, which occur
  // both in its receiver parameter and in the using clause: these are instantiated before the search, with the bounds
  // narrowed by the qualifier, see `adaptNoArgsImplicitMethod` in dotty's `Typer`. The arguments of the member don't
  // constrain them before that, as the member is selected only after the conversion is found, see `tryExt` there

  private val conversionUsingPrelude =
    """
      |class Box[+A]
      |class Pair[+A, +B]
      |class Inv[A] { def put(a: A): A = a; def self: Inv[A] = this }
      |class Inv2[A, B] { def putA(a: A): A = a; def putB(b: B): B = b }
      |trait Show[X]
      |given Show[Int] = ???
      |trait Unrelated
      |given Unrelated = ???
      |trait Tag[+X]
      |given Tag[Int] = ???
      |def box: Box[Int] = ???
      |def pair: Pair[Int, Int] = ???
      |""".stripMargin

  // `conv[Any](box).self`
  def testImplicitConversionTypeParameterFromExpectedType(): Unit = checkTextHasNoErrors(
    conversionUsingPrelude +
      """
        |implicit def conv[T](x: Box[T]): Inv[T] = new Inv[T]
        |val r: Inv[Any] = box.self
        |""".stripMargin
  )

  // `conv[Int | String](box)(given_Unrelated).put("")`
  def testImplicitConversionUsingClauseNotReferringToTypeParameter(): Unit = doEquivalenceTest(
    conversionUsingPrelude +
      s"""
         |implicit def conv[T](x: Box[T])(using Unrelated): Inv[T] = new Inv[T]
         |${START}box.put("")$END
         |""".stripMargin,
    "Int | String"
  )

  // `conv[Any](box)(given_Unrelated).self`
  def testImplicitConversionUsingClauseNotReferringToTypeParameterFromExpectedType(): Unit = checkTextHasNoErrors(
    conversionUsingPrelude +
      """
        |implicit def conv[T](x: Box[T])(using Unrelated): Inv[T] = new Inv[T]
        |val r: Inv[Any] = box.self
        |""".stripMargin
  )

  // `Ops[Int | String](box)(given_Unrelated).put("")`
  def testImplicitClassUsingClauseNotReferringToTypeParameter(): Unit = doEquivalenceTest(
    conversionUsingPrelude +
      s"""
         |implicit class Ops[T](x: Box[T])(using Unrelated) { def put(a: T): T = a }
         |${START}box.put("")$END
         |""".stripMargin,
    "Int | String"
  )

  // `conv[Int](box)(given_Show_Int).put("")`
  def testImplicitConversionUsingClauseInstantiates(): Unit = assertErrorsText(
    conversionUsingPrelude +
      """
        |implicit def conv[T](x: Box[T])(using Show[T]): Inv[T] = new Inv[T]
        |def r = box.put("")
        |""".stripMargin,
    """Error("",Type mismatch, expected: Int, actual: String)"""
  )

  // `conv[Int](box)(given_Show_Int).self`
  def testImplicitConversionUsingClauseInstantiatesDespiteExpectedType(): Unit = assertErrorsText(
    conversionUsingPrelude +
      """
        |implicit def conv[T](x: Box[T])(using Show[T]): Inv[T] = new Inv[T]
        |val r: Inv[Any] = box.self
        |""".stripMargin,
    """Error(box.self,Expression of type Inv[Int] doesn't conform to expected type Inv[Any])"""
  )

  // `conv[Int](box)(given_Show_Int).put("")`
  def testImplicitConversionContextBoundInstantiates(): Unit = assertErrorsText(
    conversionUsingPrelude +
      """
        |implicit def conv[T: Show](x: Box[T]): Inv[T] = new Inv[T]
        |def r = box.put("")
        |""".stripMargin,
    """Error("",Type mismatch, expected: Int, actual: String)"""
  )

  // `conv[Int | String, Int](pair)(given_Show_Int).putA("")`
  def testImplicitConversionUsingClauseDoesNotInstantiateOthers(): Unit = doEquivalenceTest(
    conversionUsingPrelude +
      s"""
         |implicit def conv[T, S](x: Pair[T, S])(using Show[S]): Inv2[T, S] = new Inv2[T, S]
         |${START}pair.putA("")$END
         |""".stripMargin,
    "Int | String"
  )

  // `conv[Int, Int](pair)(given_Show_Int).putB("")`
  def testImplicitConversionUsingClauseInstantiatesReferredTypeParameter(): Unit = assertErrorsText(
    conversionUsingPrelude +
      """
        |implicit def conv[T, S](x: Pair[T, S])(using Show[S]): Inv2[T, S] = new Inv2[T, S]
        |def r = pair.putB("")
        |""".stripMargin,
    """Error("",Type mismatch, expected: Int, actual: String)"""
  )

  // The type parameters of the qualifier of a selection, which occur non-variantly in its type, aren't instantiated
  // before the member is selected (see `interpolateTypeVars` in dotty's `Inferencing`), so that the arguments of
  // the member constrain them, e.g. `B` in `(A => B) => B`, the result type of `fold0` below (the examples of SCL-19251)

  private val foldOpsPrelude =
    """
      |implicit class OptionOps[A](val that: Option[A]) {
      |  def fold0[B](ifEmpty: => B): (A => B) => B = that.fold(ifEmpty)
      |}
      |implicit class SeqOps[A](val that: Seq[A]) {
      |  def foldLeft0[B](z: B): ((B, A) => B) => B = that.foldLeft(z)
      |}
      |""".stripMargin

  def testQualifierTypeParameterFromMemberArgument(): Unit = doTest(
    foldOpsPrelude +
      s"""
         |${START}Option(1).fold0(List.empty).apply(_ => List("string"))$END
         |//List[String]
         |""".stripMargin
  )

  def testQualifierTypeParameterFromMemberArgumentWithExpectedType(): Unit = checkTextHasNoErrors(
    foldOpsPrelude +
      """
        |val v4: List[Int] = Seq(1).foldLeft0(List.empty).apply((acc, x) => acc :+ x)
        |""".stripMargin
  )

  // `foldLeft0[List[Int]]`: the expected type reaches `B` through the explicit `apply`
  def testQualifierTypeParameterFromExpectedTypeOfExplicitApply(): Unit = doTest(
    foldOpsPrelude +
      s"""
         |val v4: List[Int] = ${START}Seq(1).foldLeft0(List.empty).apply((acc, x) => acc :+ x)$END
         |//List[Int]
         |""".stripMargin
  )

  // The type parameters of an invocation, which is the qualifier of a selection, which occur non-variantly in its type,
  // aren't instantiated before the member is selected either, while the others are, see `interpolateTypeVars` in
  // dotty's `Inferencing`

  private val qualifierPrelude =
    """
      |class Inv[B] { def put(b: B): B = b }
      |class Co[+B] { def get: B = ??? }
      |def inv[B](b: B): Inv[B] = new Inv[B]
      |def co[B](b: B): Co[B] = new Co[B]
      |def fn[B](b: B): (B => Int) => B = ???
      |""".stripMargin

  // `inv[Int | String](1).put("")`
  def testInvocationQualifierInvariantTypeParameterFromMemberArgument(): Unit = doEquivalenceTest(
    qualifierPrelude +
      s"""
         |${START}inv(1).put("")$END
         |""".stripMargin,
    "Int | String"
  )

  // `co[Int](1).get`
  def testInvocationQualifierCovariantTypeParameterInstantiated(): Unit = doTest(
    qualifierPrelude +
      s"""
         |${START}co(1).get$END
         |//Int
         |""".stripMargin
  )

  // `fn[Int](1).apply(...)`, `B` occurs only covariantly in `(B => Int) => B`
  def testInvocationQualifierCovariantTypeParameterInstantiatedViolated(): Unit = assertErrorsText(
    qualifierPrelude +
      """
        |fn(1).apply((x: String) => 1)
        |""".stripMargin,
    """Error(String,Type mismatch, expected: Int, actual: String)"""
  )

  private val usingQualifierPrelude =
    """
      |class Inv[A] { def put(a: A): A = a }
      |trait Show[X]
      |given Show[Int] = ???
      |trait Unrelated
      |given Unrelated = ???
      |def inv2[B](b: B)(using Unrelated): Inv[B] = new Inv[B]
      |def inv3[B](b: B)(using Show[B]): Inv[B] = new Inv[B]
      |""".stripMargin

  // the using clause doesn't refer to `B`, so it's left uninstantiated after the using clause as well,
  // `inv2[Int | String](1)(given_Unrelated).put("")`
  def testInvocationQualifierUsingClauseNotReferringToTypeParameter(): Unit = doEquivalenceTest(
    usingQualifierPrelude +
      s"""
         |${START}inv2(1).put("")$END
         |""".stripMargin,
    "Int | String"
  )

  // `B` occurs in the preceding clause and in the using clause, so it's instantiated before the search,
  // `inv3[Int](1)(given_Show_Int).put("")`
  def testInvocationQualifierUsingClauseInstantiates(): Unit = assertErrorsText(
    usingQualifierPrelude +
      """
        |def r = inv3(1).put("")
        |""".stripMargin,
    """Error("",Type mismatch, expected: Int, actual: String)"""
  )

  // `inv[Int | String](1).put("")`
  def testInvocationQualifierInParentheses(): Unit = doEquivalenceTest(
    qualifierPrelude +
      s"""
         |${START}(inv(1)).put("")$END
         |""".stripMargin,
    "Int | String"
  )

  // A type parameter, which is left uninstantiated after the last argument clause, e.g. after a using clause, which
  // doesn't refer to it, is instantiated to its upper bound, if it occurs non-variantly and has only an upper bound,
  // see ScTypePolymorphicType.polymorphicTypeSubstitutor

  private val remainingPrelude =
    """
      |trait F[A]
      |trait Tc
      |given Tc = ???
      |def f[Z](g: Z => Int)(using Tc): F[Z] = ???
      |def k[Z](g: Z => Int)(b: Int): List[Z] = ???
      |def g[Z <: AnyRef](i: Int): F[Z] = ???
      |def u[Z]: F[Z] = ???
      |""".stripMargin

  // `f[String]((a: String) => 1)(given_Tc)`
  def testUsingClauseInvariantTypeParameterBoundedFromAbove(): Unit = doTest(
    remainingPrelude +
      s"""
         |${START}f((a: String) => 1)$END
         |//F[String]
         |""".stripMargin
  )

  // `Tuple2.apply[F[String], Int](f[String]((a: String) => 1)(given_Tc), 1)`
  def testUsingClauseInvariantTypeParameterBoundedFromAboveInTuple(): Unit = doTest(
    remainingPrelude +
      s"""
         |${START}(f((a: String) => 1), 1)$END
         |//(F[String], Int)
         |""".stripMargin
  )

  // `g[Object](1)`
  def testInvariantTypeParameterWithDeclaredUpperBound(): Unit = doTest(
    remainingPrelude +
      s"""
         |${START}g(1)$END
         |//F[AnyRef]
         |""".stripMargin
  )

  // the expected type instantiates it before, `g[String](1)`
  def testInvariantTypeParameterWithDeclaredUpperBoundFromExpectedType(): Unit = checkTextHasNoErrors(
    remainingPrelude +
      """
        |val x: F[String] = g(1)
        |""".stripMargin
  )

  // `k[Nothing]((a: String) => 1)(1)`, as it occurs covariantly
  def testCovariantTypeParameterBoundedFromAbove(): Unit = doTest(
    remainingPrelude +
      s"""
         |${START}k((a: String) => 1)(1)$END
         |//List[Nothing]
         |""".stripMargin
  )

  // `u[Nothing]`
  def testUnboundedInvariantTypeParameter(): Unit = doTest(
    remainingPrelude +
      s"""
         |${START}u$END
         |//F[Nothing]
         |""".stripMargin
  )

  // The members of a qualifier with uninstantiated type parameters are looked up as the compiler does

  private val lookupPrelude =
    """
      |class Box[T](val x: T)
      |class Foo
      |class Fn[T] { def invoke(implicit ev: T): T = ??? }
      |def bar[T](x: T): Fn[T] = ???
      |def f[F[_], T, U]: F[T] | F[U] = ???
      |def a: (Int, String) = ???
      |trait SemiGroup[T] { def append(x: T, y: T): T }
      |object SemiGroup {
      |  implicit class InfixAppend[T: SemiGroup](self: T) { def |+| (other: T): T = ??? }
      |}
      |given SemiGroup[String] = ???
      |import SemiGroup.InfixAppend
      |""".stripMargin

  // `Box[Int](3).x.toLong`, `T` occurs covariantly in the type `Box[T]#x` of the stable reference, so it's instantiated
  def testStableReferenceQualifierTypeParameterInstantiated(): Unit = doTest(
    lookupPrelude +
      s"""
         |${START}Box(3).x.toLong$END
         |//Long
         |""".stripMargin
  )

  // `a.apply[(Int, String)](1).length`, the match type `Tuple.Elem[This, 1]` is reduced to `String` for the lookup
  def testMatchTypeQualifierTypeParameterInstantiated(): Unit = doTest(
    lookupPrelude +
      s"""
         |${START}a(1).length$END
         |//Int
         |""".stripMargin
  )

  // `f[[_] =>> Any, Any, Any].toString`, rather than an ambiguous conversion of `Array`
  def testHigherKindedQualifierTypeParameterMember(): Unit = doTest(
    lookupPrelude +
      s"""
         |${START}f.toString$END
         |//String
         |""".stripMargin
  )

  // `bar[Foo](new Foo).invoke(evidence)`, `T` is instantiated before the implicit search, as the qualifier constrains it
  def testQualifierTypeParameterInstantiatedForImplicitSearch(): Unit = checkTextHasNoErrors(
    lookupPrelude +
      """
        |def search = {
        |  implicit val evidence: Foo = new Foo
        |  bar(new Foo).invoke
        |}
        |""".stripMargin
  )

  // `InfixAppend[String]("abc")(given_SemiGroup_String).|+|("def")`, the instance `"abc"` is widened for the search
  def testConversionTypeParameterWidenedForImplicitSearch(): Unit = doTest(
    lookupPrelude +
      s"""
         |${START}"abc" |+| "def"$END
         |//String
         |""".stripMargin
  )

  // The type parameters, which the qualifier leaves uninstantiated, are distinct from those of the selected member,
  // even if it's the same method, see QualifierTypeParameters

  private val sameMemberPrelude =
    """
      |class Inv[A] { def map[B](f: A => B): Inv[B] = new Inv[B] }
      |object Inv {
      |  implicit class InvOps[A](x: Inv[A]) { def andThen[C](f: A => C): Inv[C] = new Inv[C] }
      |}
      |extension [A](x: Inv[A]) def andThen2[C](f: A => C): Inv[C] = new Inv[C]
      |def inv: Inv[Int] = ???
      |""".stripMargin

  // `inv.map[Int](_ + 1).map[String](_.toString)`
  def testInvocationQualifierOfSameMethod(): Unit = doTest(
    sameMemberPrelude +
      s"""
         |${START}inv.map(_ + 1).map(_.toString)$END
         |//Inv[String]
         |""".stripMargin
  )

  // `Set.apply[Int](1).map[Int](_ + 1).map[String](_.toString)`
  def testInvocationQualifierOfSameMethodOfSet(): Unit = doTest(
    s"""
       |${START}Set(1).map(_ + 1).map(_.toString)$END
       |//Set[String]
       |""".stripMargin
  )

  // `InvOps[String](InvOps[Int](inv).andThen[String](_.toString)).andThen[Int](_.length)`
  def testInvocationQualifierOfSameMethodOfConversion(): Unit = doTest(
    sameMemberPrelude +
      s"""
         |${START}inv.andThen(_.toString).andThen(_.length)$END
         |//Inv[Int]
         |""".stripMargin
  )

  // `andThen2[String](andThen2[Int](inv)[String](_.toString))[Int](_.length)`
  def testInvocationQualifierOfSameExtensionMethod(): Unit = doTest(
    sameMemberPrelude +
      s"""
         |${START}inv.andThen2(_.toString).andThen2(_.length)$END
         |//Inv[Int]
         |""".stripMargin
  )

  private val operatorPrelude =
    """
      |class Ops[B] { infix def put(b: B): B = b; def +:(b: B): B = b }
      |def ops[B](b: B): Ops[B] = new Ops[B]
      |""".stripMargin

  // `ops[Int | String](1).put("")`
  def testInvocationOperandOfInfixOperation(): Unit = doEquivalenceTest(
    operatorPrelude +
      s"""
         |${START}ops(1) put ""$END
         |""".stripMargin,
    "Int | String"
  )

  // `ops[Int | String](1).+:("")`
  def testInvocationOperandOfRightAssociativeOperation(): Unit = doEquivalenceTest(
    operatorPrelude +
      s"""
         |${START}"" +: ops(1)$END
         |""".stripMargin,
    "Int | String"
  )

  // `neg[Any](1).unary_-`
  def testInvocationOperandOfPrefixOperation(): Unit = checkTextHasNoErrors(
    """
      |class Neg[B] { def unary_- : Neg[B] = this }
      |def neg[B](b: B): Neg[B] = new Neg[B]
      |val r: Neg[Any] = -neg(1)
      |""".stripMargin
  )

  // `A` occurs in the upper bound of `B`, which is invariant in `Inv[B]`, so it's left uninstantiated as well, rather
  // than instantiated to `Nothing`, which would make `B <: Nothing`, see `variances` in dotty's `Inferencing`,
  // `q[Int, Int](1).put(i)`
  def testInvocationQualifierTypeParameterInBoundOfInvariant(): Unit = doTest(
    qualifierPrelude +
      s"""
         |def q[A <: AnyVal, B <: A](x: Int): Inv[B] = new Inv[B]
         |val i: Int = 1
         |${START}q(1).put(i)$END
         |//Int
         |""".stripMargin
  )

  def testInvocationQualifierTypeParameterInBoundOfInvariantHighlighting(): Unit = checkTextHasNoErrors(
    qualifierPrelude +
      """
        |def q[A <: AnyVal, B <: A](x: Int): Inv[B] = new Inv[B]
        |val r = q(1).put(1)
        |""".stripMargin
  )

  private val contextOpsPrelude =
    """
      |case class Context(ctx: String)
      |implicit class ContextOps[R >: Null](c: Context) {
      |  def execute(f: Context ?=> R): R = f(using c)
      |}
      |val c = Context("Here")
      |""".stripMargin

  // `ContextOps[String](c).execute(...)` (SCL-23573)
  def testImplicitConversionTypeParameterFromMemberArgument(): Unit = doTest(
    contextOpsPrelude +
      s"""
         |${START}c.execute { "result: " + summon[Context].ctx }$END
         |//String
         |""".stripMargin
  )

  def testImplicitConversionTypeParameterFromMemberArgumentHighlighting(): Unit = checkTextHasNoErrors(
    contextOpsPrelude +
      """
        |val r: String = c.execute { "result: " + summon[Context].ctx }
        |""".stripMargin
  )

  def testEtaExpansion(): Unit = doTest(
    prelude +
      s"""
         |val r = ${START}foo(1)$END
         |//Int => Int
         |""".stripMargin
  )

  def testEtaExpansionWithExpectedType(): Unit = checkTextHasNoErrors(
    prelude +
      """
        |val r: String => Any = foo(1)
        |""".stripMargin
  )

  def testFunctionLiteralParameterType(): Unit = doTest(
    s"""
       |def foo[A](a: A)(f: A => Int): A = a
       |foo(1)(x => ${START}x$END + 1)
       |//Int
       |""".stripMargin
  )

  def testFunctionLiteralInstantiates(): Unit = assertErrorsText(
    s"""
       |def foo[A](a: A)(f: A => Int)(b: A): A = a
       |foo(1)(x => 1)("")
       |""".stripMargin,
    """Error("",Type mismatch, expected: Int, actual: String)"""
  )

  def testFunctionLiteralInstantiatesNested(): Unit = assertErrorsText(
    s"""
       |def foo[A](a: A)(f: List[A] => Int)(b: A): A = a
       |foo(1)(x => 1)("")
       |""".stripMargin,
    """Error("",Type mismatch, expected: Int, actual: String)"""
  )

  def testFunctionLiteralInstantiatesContravariant(): Unit = assertErrorsText(
    prelude +
      s"""
         |def bar[A](a: A)(f: Contra[A] => Int)(b: A): A = a
         |bar(1)(x => 1)("")
         |""".stripMargin,
    """Error("",Type mismatch, expected: Int, actual: String)"""
  )

  // a placeholder with a type ascription has a type, so it doesn't instantiate the type parameter, which its parameter
  // type refers to, before it is typed, `delegate[U]((x: U) => push[U](out, x))`
  def testTypedPlaceholderDoesNotInstantiate(): Unit = checkTextHasNoErrors(
    """
      |class Outlet[T]
      |def push[T](out: Outlet[T], elem: T): Unit = ()
      |def delegate[T](f: T => Unit): Unit = ()
      |def send[U](out: Outlet[U]) = delegate(push(out, _: U))
      |""".stripMargin
  )

  // `delegate[Any]((x: Any) => push(out, x))`, which is a type mismatch, the compiler reports it for `out`,
  // as it infers `push[Any]`
  def testUntypedPlaceholderInstantiates(): Unit = assertErrorsText(
    """
      |class Outlet[T]
      |def push[T](out: Outlet[T], elem: T): Unit = ()
      |def delegate[T](f: T => Unit): Unit = ()
      |def send[U](out: Outlet[U]) = delegate(push(out, _))
      |""".stripMargin,
    """Error(_,Type mismatch, expected: U, actual: Any)"""
  )

  // the type parameters, which the bound a type parameter is instantiated to refers to, are instantiated as well,
  // see `IsFullyDefinedAccumulator` in dotty

  def testFunctionLiteralInstantiatesToUpperBoundOfOtherTypeParameter(): Unit = doTest(
    s"""
       |def foo[A, B <: A](a: A, f: B => Int): B = ???
       |foo(1, x => ${START}x$END.hashCode)
       |//Int
       |""".stripMargin
  )

  def testFunctionLiteralInstantiatesOtherTypeParameter(): Unit = assertErrorsText(
    """
      |def bar[A, B <: A](a: A, f: B => Int, c: A): A = a
      |bar(1, x => 1, "")
      |""".stripMargin,
    """Error("",Type mismatch, expected: Int, actual: String)"""
  )

  def testFunctionLiteralInstantiatesToLowerBoundOfOtherTypeParameter(): Unit = doTest(
    s"""
       |def qux[A, B >: List[A]](a: A, f: B => Int): B = ???
       |qux(1, x => ${START}x$END.size)
       |//List[Int]
       |""".stripMargin
  )

  // a type parameter, the upper bound of which refers to the type parameter itself, is instantiated from below

  def testFunctionLiteralInstantiatesFBoundedTypeParameter(): Unit = doTest(
    s"""
       |trait Ord[A]
       |def baz[A <: Ord[A]](f: A => Int): A = ???
       |baz(x => ${START}x$END.hashCode)
       |//Nothing
       |""".stripMargin
  )

  def testFunctionLiteralInstantiatesFBoundedTypeParameterConstrained(): Unit = doTest(
    s"""
       |trait Ord[A]
       |class D extends Ord[D]
       |def baz[A <: Ord[A]](a: A, f: A => Int): A = a
       |baz(new D, x => ${START}x$END.hashCode)
       |//D
       |""".stripMargin
  )

  def testFunctionLiteralWithExplicitParameterType(): Unit = doEquivalenceTest(
    s"""
       |def foo[A](a: A)(f: A => Int)(b: A): A = a
       |${START}foo(1)((x: Any) => 1)("")$END
       |""".stripMargin,
    "Int | String"
  )

  def testFunctionLiteralResultType(): Unit = doEquivalenceTest(
    s"""
       |def foo[A, B](a: A)(f: Int => B)(b: B): B = b
       |${START}foo(1)(x => 1)("")$END
       |""".stripMargin,
    "Int | String"
  )

  def testFunctionLiteralPartiallyTyped(): Unit = assertErrorsText(
    s"""
       |def foo[A, B](a: A, b: B)(f: (A, B) => Int)(a2: A, b2: B): (A, B) = (a, b)
       |foo(1, 1)((x: Any, y) => 1)("", "")
       |""".stripMargin,
    """Error("",Type mismatch, expected: Int, actual: String)"""
  )

  // The arguments of a clause are typed in the order of the parameters, a function literal instantiates the type
  // parameters from the preceding arguments only, see `reorder` and `matchArgs` in dotty's `Applications`

  private val sameClausePrelude = "def foo[A](a: A, f: A => Int, b: A): A = a\n"

  def testFunctionLiteralInstantiatesForFollowingArgument(): Unit = assertErrorsText(
    sameClausePrelude + """foo(1, x => 1, "")""",
    """Error("",Type mismatch, expected: Int, actual: String)"""
  )

  def testFunctionLiteralParameterTypeFromPrecedingArguments(): Unit = doTest(
    sameClausePrelude +
      s"""foo(1, x => ${START}x$END, "")
         |//Int""".stripMargin
  )

  def testExpectedTypeAfterFunctionLiteral(): Unit = doTest(
    sameClausePrelude +
      s"""foo(1, x => 1, $START""$END)
         |//expected: Int""".stripMargin
  )

  def testNumericWideningAfterFunctionLiteral(): Unit = doTest(
    sameClausePrelude +
      s"""${START}foo(1L, x => 1, 1)$END
         |//Long""".stripMargin
  )

  def testImplicitConversionAfterFunctionLiteral(): Unit = checkTextHasNoErrors(
    sameClausePrelude +
      """import scala.language.implicitConversions
        |class B
        |implicit def s2b(s: String): B = new B
        |val r: B = foo(new B, x => 1, "s")
        |""".stripMargin
  )

  def testFunctionLiteralAfterAllArguments(): Unit = doEquivalenceTest(
    s"""def foo[A](a: A, b: A, f: A => Int): A = a
       |foo(1, "", x => ${START}x$END.hashCode)
       |""".stripMargin,
    "Int | String"
  )

  def testFunctionLiteralFirst(): Unit = doTest(
    s"""def foo[A](f: A => Int, a: A): A = a
       |foo(x => ${START}x$END.hashCode, 1)
       |//Any""".stripMargin
  )

  def testNamedArgumentsInParameterOrder(): Unit = assertErrorsText(
    sameClausePrelude + """foo(b = 1L, f = x => 1, a = 1)""",
    """Error(1L,Type mismatch, expected: Int, actual: Long)"""
  )

  def testNamedArgumentsInParameterOrderParameterType(): Unit = doTest(
    sameClausePrelude +
      s"""foo(b = 1L, f = x => ${START}x$END, a = 1)
         |//Int""".stripMargin
  )

  def testDefaultArgumentBeforeFunctionLiteral(): Unit = assertErrorsText(
    """def foo[A](a: A = 1, f: A => Int, b: A): A = a
      |foo(f = x => 1, b = "")
      |""".stripMargin,
    """Error("",Type mismatch, expected: Int, actual: String)"""
  )

  def testOverloadNarrowedByFollowingArgument(): Unit = checkTextHasNoErrors(
    """def foo(a: Int, g: Int => Int, b: Int): Int = 1
      |def foo(a: Int, g: String => Int, b: String): Int = 2
      |val r = foo(1, x => x.length, "")
      |""".stripMargin
  )

  // The arguments found for a using clause constrain the type parameters, as any arguments do. Only the type
  // parameters, which the preceding argument clauses constrain and which the using clause refers to, are instantiated
  // before the search, see `tvarsInParams` and `instantiateSelected` in dotty's `Inferencing`

  private val usingPrelude =
    """
      |trait Foo[+A]
      |given Foo[Int] = ???
      |""".stripMargin

  def testLeadingUsingClause(): Unit = doEquivalenceTest(
    usingPrelude +
      s"""
         |def foo[A](using Foo[A])(a: A): A = a
         |${START}foo("")$END
         |""".stripMargin,
    "Int | String"
  )

  def testLeadingUsingClauseHighlighting(): Unit = checkTextHasNoErrors(
    usingPrelude +
      """
        |def foo[A](using Foo[A])(a: A): Int = 1
        |val r = foo("")
        |""".stripMargin
  )

  def testLeadingUsingClauseInvariant(): Unit = assertErrorsText(
    """
      |trait TC[X]
      |given TC[Int] = ???
      |def foo[A](using TC[A])(a: A): A = a
      |foo("")
      |""".stripMargin,
    """Error("",Type mismatch, expected: Int, actual: String)"""
  )

  def testUsingClauseAfterUsingClauseInstantiates(): Unit = assertErrorsText(
    usingPrelude +
      """
        |def foo[A](using Foo[A])(using Foo[A])(a: A): A = a
        |foo("")
        |""".stripMargin,
    """Error("",Type mismatch, expected: Int, actual: String)"""
  )

  def testUsingClauseInstantiatesCovariant(): Unit = assertErrorsText(
    usingPrelude +
      """
        |def foo[A](a: A)(using Foo[A])(b: A): A = a
        |foo(1)("")
        |""".stripMargin,
    """Error("",Type mismatch, expected: Int, actual: String)"""
  )

  def testUsingClauseConstrainsOtherTypeParameters(): Unit = doEquivalenceTest(
    usingPrelude +
      s"""
         |def foo[A, B](a: A)(using Foo[B])(b: B): B = b
         |${START}foo(1)("")$END
         |""".stripMargin,
    "Int | String"
  )

  def testUsingClauseNotReferringToTypeParameter(): Unit = doEquivalenceTest(
    usingPrelude +
      s"""
         |def foo[A](a: A)(using Foo[Int])(b: A): A = a
         |${START}foo(1)("")$END
         |""".stripMargin,
    "Int | String"
  )

  def testUsingClauseLast(): Unit = doTest(
    s"""
       |def foo[A](a: A)(using Ordering[A]): A = a
       |${START}foo(1)$END
       |//Int
       |""".stripMargin
  )

  def testUsingClauseLastUpperBound(): Unit = doTest(
    s"""
       |def foo[A](f: A => Unit)(using Ordering[A]): A = ???
       |${START}foo((x: Int) => ())$END
       |//Int
       |""".stripMargin
  )

  def testUsingClauseInstantiates(): Unit = assertErrorsText(
    s"""
       |def foo[A](a: A)(using Ordering[A])(b: A): A = a
       |foo(1)("")
       |""".stripMargin,
    """Error("",Type mismatch, expected: Int, actual: String)"""
  )

  def testUsingClauseDoesNotInstantiateOthers(): Unit = doTest(
    s"""
       |trait TC[X]
       |given TC[String] = ???
       |def foo[A, B](a: A)(using TC[B])(b: B): (A, B) = (a, b)
       |${START}foo(1)("")$END
       |//(Int, String)
       |""".stripMargin
  )

  // only the upper bound of `A >: Int <: AnyVal` is constrained by the first clause, so `A` is maximized
  def testUsingClauseInstantiatesToUpperBound(): Unit = doTest(
    prelude +
      s"""
         |trait TC[X]
         |given TC[AnyVal] = ???
         |def bar[A >: Int](c: Contra[A])(using TC[A])(b: A): A = b
         |${START}bar(new Contra[AnyVal])(true)$END
         |//AnyVal
         |""".stripMargin
  )

  def testUsingClauseInstantiatesToUpperBoundHighlighting(): Unit = checkTextHasNoErrors(
    prelude +
      """
        |trait TC[X]
        |given TC[AnyVal] = ???
        |def bar[A >: Int](c: Contra[A])(using TC[A])(b: A): A = b
        |val r = bar(new Contra[AnyVal])(true)
        |""".stripMargin
  )

  // the extension receiver is an applied argument clause, so `A >: Int` from it instantiates `A` before the search
  def testExtensionUsingClauseInstantiates(): Unit = assertErrorsText(
    usingPrelude +
      """
        |extension [A](x: A) def ext(using Foo[A])(b: A): A = b
        |1.ext("")
        |""".stripMargin,
    """Error("",Type mismatch, expected: Int, actual: String)"""
  )

  // The using clause after the receiver of an extension is applied to the selected extension method, so the type
  // parameters of the extension, which it doesn't refer to, are left uninstantiated, as after the receiver, see
  // `NonValueFunctionTypes`, `ext[Int | String](1)(given_Unrelated)("")`
  def testExtensionUsingClauseNotReferringToTypeParameter(): Unit = doEquivalenceTest(
    s"""
       |trait Unrelated
       |given Unrelated = ???
       |extension [A](a: A)(using Unrelated) def ext(b: A): A = b
       |${START}1.ext("")$END
       |""".stripMargin,
    "Int | String"
  )

  def testExtensionUsingClauseNotReferringToTypeParameterHighlighting(): Unit = checkTextHasNoErrors(
    """
      |trait Unrelated
      |given Unrelated = ???
      |extension [A](a: A)(using Unrelated) def ext(b: A): A = b
      |val r = 1.ext("")
      |""".stripMargin
  )

  // The type parameters of the extension are left uninstantiated after the using clause, which a type clause follows,
  // as after one, which an argument clause follows, `both[Int | String](1)(given_Unrelated)[String]("", "")`
  def testExtensionUsingClauseFollowedByTypeClause(): Unit = doEquivalenceTest(
    s"""
       |trait Unrelated
       |given Unrelated = ???
       |extension [A](a: A)(using Unrelated) def both[B](b: B, c: A): (A, B) = (a, b)
       |${START}1.both("", "")$END
       |""".stripMargin,
    "(Int | String, String)"
  )

  def testExtensionUsingClauseFollowedByTypeClauseHighlighting(): Unit = checkTextHasNoErrors(
    """
      |trait Unrelated
      |given Unrelated = ???
      |extension [A](a: A)(using Unrelated) def both[B](b: B, c: A): (A, B) = (a, b)
      |val r = 1.both("", "")
      |""".stripMargin
  )

  // the explicit type arguments are those of the type clause, which follows the using clause
  def testExtensionUsingClauseFollowedByTypeClauseExplicitTypeArguments(): Unit = doEquivalenceTest(
    s"""
       |trait Unrelated
       |given Unrelated = ???
       |extension [A](a: A)(using Unrelated) def both[B](b: B, c: A): (A, B) = (a, b)
       |${START}1.both[String]("", "")$END
       |""".stripMargin,
    "(Int | String, String)"
  )

  // The function literal instantiates `A >: Int`, which is left uninstantiated after the using clause,
  // `fmap[Box, Int](Box.apply[Int](42))(given_Functor_Box)[Int]((_$3: Int) => _$3 + 1)`
  def testExtensionUsingClauseFollowedByTypeClauseFunctionLiteral(): Unit = doTest(
    s"""
       |trait Functor[F[_]]
       |case class Box[A](value: A)
       |given Functor[Box] = ???
       |extension [F[_], A](fa: F[A])(using Functor[F]) def fmap[B](f: A => B): F[B] = ???
       |val m = ${START}Box(42).fmap(_ + 1)$END
       |//Box[Int]
       |""".stripMargin
  )

  // no argument clause is applied before the search, so `A` isn't instantiated, although the expected type
  // constrains it to `A <: AnyVal`
  def testLeadingUsingClauseUpperBoundFromExpectedType(): Unit = doTest(
    s"""
       |trait TC[X]
       |given TC[Int] = ???
       |def bar[A](using TC[A])(a: A): A = a
       |val r: AnyVal = ${START}bar(1)$END
       |//Int
       |""".stripMargin
  )

  def testLeadingUsingClauseUpperBoundFromExpectedTypeHighlighting(): Unit = checkTextHasNoErrors(
    """
      |trait TC[X]
      |given TC[Int] = ???
      |def bar[A](using TC[A])(a: A): A = a
      |val r: AnyVal = bar(1)
      |""".stripMargin
  )

  // A type parameter, which only occurs in the bound of another one, which the using clause refers to, isn't
  // instantiated before the search. The other one is searched for with its bound, in which the type parameter is
  // approximated by its bounds, so that their parts are in the implicit scope, see `wildApprox` in dotty's
  // `ProtoTypes` (dotty's test i1857)

  private val boundPrelude =
    """
      |trait CommandeerDSL[Host]
      |object CommandeerDSL {
      |  def apply[Host, DSL <: CommandeerDSL[Host]](host: Host)(implicit dsl: DSL): DSL = dsl
      |}
      |trait Foo
      |object Foo { implicit val fooDSL: FooDSL = new FooDSL {} }
      |trait FooDSL extends CommandeerDSL[Foo]
      |""".stripMargin

  def testUsingClauseTypeParameterInBoundOfOther(): Unit = doTest(
    boundPrelude +
      s"""
         |${START}CommandeerDSL(null.asInstanceOf[Foo])$END
         |//FooDSL
         |""".stripMargin
  )

  def testUsingClauseTypeParameterInBoundOfOtherHighlighting(): Unit = checkTextHasNoErrors(
    boundPrelude +
      """
        |val kevin = CommandeerDSL(null.asInstanceOf[Foo])
        |""".stripMargin
  )

  def testUsingClauseTypeParameterInBoundOfOtherAboveLowerBoundHighlighting(): Unit = checkTextHasNoErrors(
    anyDSLPrelude +
      """
        |def viaBound[Host, DSL <: CDSL[Host]](host: Host)(using dsl: DSL): Host = host
        |val b = viaBound(new Foo)
        |""".stripMargin
  )

  // unlike `Host`, which the using clause refers to directly, so that it is instantiated before the search
  def testUsingClauseTypeParameterInstantiatedToLowerBound(): Unit = assertErrorsText(
    anyDSLPrelude +
      """
        |def direct[Host](host: Host)(using dsl: CDSL[Host]): Host = host
        |val d = direct(new Foo)
        |""".stripMargin,
    """Error(direct(new Foo),No implicit arguments of type: CDSL[Foo])"""
  )

  def testUsingClauseTypeParameterInBoundOfOtherFromExpectedType(): Unit = checkTextHasNoErrors(
    """
      |trait CDSL[+H]
      |trait Bar
      |object Bar { implicit val barDSL: CDSL[Bar] = new CDSL[Bar] {} }
      |def app2[Host, DSL <: CDSL[Host]](implicit dsl: DSL): DSL = dsl
      |val e4: CDSL[Bar] = app2
      |""".stripMargin
  )

  // the prototype of an argument has the bound, in which the other type parameter is approximated by its bounds
  def testFunctionLiteralParameterTypeFromBoundOfTypeParameter(): Unit = doTest(
    s"""
       |def h[A, F <: A => Int](a: A)(f: F): F = f
       |h(1)(x => ${START}x$END + 1)
       |//Int
       |""".stripMargin
  )

  // Option.fold[B](ifEmpty: => B)(f: A => B): B, the parameter type of `f` doesn't refer to `B`,
  // so `B` is inferred from both clauses

  def testOptionFoldNone(): Unit = doTest(
    prelude +
      s"""
         |${START}opt.fold(None)(x => Some(x))$END
         |//Option[Int]
         |""".stripMargin
  )

  def testOptionFoldNoneHighlighting(): Unit = checkTextHasNoErrors(
    prelude +
      """
        |val r1: Option[Int] = opt.fold(None)(x => Some(x))
        |val r2 = opt.fold(None)(x => Some(x)).map(_ + 1)
        |""".stripMargin
  )

  def testOptionFoldNoneToOtherType(): Unit = doTest(
    prelude +
      s"""
         |${START}opt.fold(None)(x => Some(x.toString))$END
         |//Option[String]
         |""".stripMargin
  )

  def testOptionFoldNonePlaceholder(): Unit = doTest(
    prelude +
      s"""
         |${START}opt.fold(None)(Some(_))$END
         |//Option[Int]
         |""".stripMargin
  )

  def testOptionFoldOptionEmpty(): Unit = doTest(
    prelude +
      s"""
         |${START}opt.fold(Option.empty)(x => Some(x))$END
         |//Option[Int]
         |""".stripMargin
  )

  def testOptionFoldListEmpty(): Unit = doTest(
    prelude +
      s"""
         |${START}opt.fold(List.empty)(x => List(x.toString))$END
         |//List[String]
         |""".stripMargin
  )

  def testOptionFoldNil(): Unit = doTest(
    prelude +
      s"""
         |${START}opt.fold(Nil)(x => List(x))$END
         |//List[Int]
         |""".stripMargin
  )

  def testFoldLeftNoneWithExplicitParameterType(): Unit = doTest(
    prelude +
      s"""
         |${START}lst.foldLeft(None)((acc: Option[Int], x) => Some(x))$END
         |//Option[Int]
         |""".stripMargin
  )

  def testFoldLeftListEmptyWithExplicitParameterType(): Unit = doTest(
    prelude +
      s"""
         |${START}lst.foldLeft(List.empty)((acc: List[String], x) => x.toString :: acc)$END
         |//List[String]
         |""".stripMargin
  )

  // A parameter type, which refers to a preceding parameter of the same argument clause, refers to its argument
  // (SCL-23942)

  private val animalPrelude =
    """
      |trait Animal:
      |  type Food
      |class Dog extends Animal:
      |  type Food = DogFood
      |class DogFood
      |class CatFood
      |def feedAnimal[A <: Animal](animal: A, food: animal.Food): Unit = ???
      |""".stripMargin

  def testParameterTypeDependentOnPrecedingParameter(): Unit = checkTextHasNoErrors(
    animalPrelude +
      """
        |val f = feedAnimal(new Dog, new DogFood)
        |""".stripMargin
  )

  def testParameterTypeDependentOnPrecedingParameterViolated(): Unit = assertErrorsText(
    animalPrelude +
      """
        |val f = feedAnimal(new Dog, new CatFood)
        |""".stripMargin,
    """Error(new CatFood,Type mismatch, expected: Dog#Food, actual: CatFood)"""
  )

  // The type of a using parameter, which refers to a preceding using parameter, refers to the argument found for it

  private val mirrorPrelude =
    """
      |import scala.deriving.Mirror
      |def from[A](value: Product)(using mirror: Mirror.ProductOf[A], ev: value.type <:< mirror.MirroredElemTypes): A = ???
      |case class P(i: Int, s: String)
      |""".stripMargin

  def testUsingParameterTypeDependentOnPrecedingUsingParameter(): Unit = checkTextHasNoErrors(
    mirrorPrelude +
      """
        |val t = (1, "a")
        |val p = from[P](t)
        |""".stripMargin
  )

  def testUsingParameterTypeDependentOnPrecedingUsingParameterNotFound(): Unit = assertErrorsText(
    mirrorPrelude +
      """
        |val t = (1, 2)
        |val p = from[P](t)
        |""".stripMargin,
    """Error(from[P](t),No implicit arguments of type: (Int, Int) <:< (Int, String))"""
  )
}

/**
 * The known limitations of [[Scala3DeferredTypeParameterInstantiationTest]], the expected results are the compiler's.
 * These tests pass, as long as the results differ, move a test there, once it fails.
 */
class Scala3DeferredTypeParameterInstantiationFailingTest extends DeferredTypeParameterInstantiationTestBase {
  override protected def supportedIn(version: ScalaVersion): Boolean =
    version >= LatestScalaVersions.Scala_3_0

  override protected def shouldPass: Boolean = false

  // `List.apply[Int]("")`: the compiler gives the erroneous argument the type it has to conform to, so it constrains
  // `A`. The type of an invocation with a problem is its polymorphic type, without the constraints of the arguments
  // (see `localTypeInferenceWithApplicabilityExt` in `InferUtil`), so `A <: Int`, which the expected type narrows it
  // to, is instantiated to `Nothing`, `List[Nothing]`
  def testUpperBoundFromExpectedTypeViolatedType(): Unit = doTest(
    s"""
       |val r: List[Int] = ${START}List("")$END
       |//List[Int]
       |""".stripMargin
  )

  // The type parameters, which are instantiated before an implicit search, are those, the bounds of which differ from
  // the declared ones (see `typeParametersInstantiatedForImplicitSearch` in `InferUtil`), rather than those, which
  // occur in the parameter types of the preceding argument clauses, as in dotty (see `tvarsInParams` in dotty's
  // `Inferencing`). So a type parameter, the bounds of which are narrowed otherwise, e.g. by the expected type or by
  // substitution, is instantiated as well.

  // `A` doesn't occur in the preceding argument clause, so it isn't instantiated before the search, although
  // its upper bound `T` is substituted by `AnyVal`
  def testUsingClauseSubstitutedUpperBound(): Unit = doTest(
    s"""
       |trait TC[X]
       |given TC[Int] = ???
       |class C[T] { def foo[A <: T](a: Int)(using TC[A])(b: A): A = b }
       |${START}new C[AnyVal].foo(0)(1)$END
       |//Int
       |""".stripMargin
  )

  def testUsingClauseSubstitutedUpperBoundHighlighting(): Unit = checkTextHasNoErrors(
    """
      |trait TC[X]
      |given TC[Int] = ???
      |class C[T] { def foo[A <: T](a: Int)(using TC[A])(b: A): A = b }
      |val r = new C[AnyVal].foo(0)(1)
      |""".stripMargin
  )

  // `A` doesn't occur in the preceding argument clause, so it isn't instantiated before the search, although
  // the expected type constrains it to `A <: AnyVal`
  def testUsingClauseUpperBoundFromExpectedType(): Unit = doTest(
    s"""
       |trait TC[X]
       |given TC[Int] = ???
       |def make[A](x: Int)(using TC[A]): A = ???
       |val r: AnyVal = ${START}make(1)$END
       |//Int
       |""".stripMargin
  )

  def testUsingClauseUpperBoundFromExpectedTypeHighlighting(): Unit = checkTextHasNoErrors(
    """
      |trait TC[X]
      |given TC[Int] = ???
      |def make[A](x: Int)(using TC[A]): A = ???
      |val r: AnyVal = make(1)
      |""".stripMargin
  )

  // A bound, which refers to another type parameter, isn't solved together with the constraints on that type
  // parameter: the solution of the constraints of the clause alone is substituted into it, see
  // `constraintsWithTypeParameterBounds` in `InferUtil`, while dotty keeps the bound in the constraint

  // `Host = String` from the last clause is substituted into `DSL <: CDSL[Host]`, which contradicts `DSL >: CDSL[Bar]`
  def testUsingClauseTypeParameterInBoundOfOtherNotInstantiated(): Unit = doEquivalenceTest(
    s"""
       |trait CDSL[+H]
       |trait Bar
       |object Bar { implicit val barDSL: CDSL[Bar] = new CDSL[Bar] {} }
       |def app[Host, DSL <: CDSL[Host]](host: Host)(using dsl: DSL)(h: Host): Host = h
       |${START}app(null.asInstanceOf[Bar])("")$END
       |""".stripMargin,
    "Bar | String"
  )

  // the bound `V >: T`, which the receiver narrows `V` to, is dropped, so `T >: String` doesn't constrain `V`,
  // `accept[String | Int](fresh[String])(42)`
  def testExtensionReceiverTypeParameterFromMemberArgument(): Unit = doEquivalenceTest(
    """
      |class Entry[-K, +V]
      |extension [V](entry: Entry[String, V]) def accept(value: V): V = value
      |def fresh[T]: Entry[T, T] = ???
      |""".stripMargin +
      s"""
         |${START}fresh.accept(42)$END
         |""".stripMargin,
    "String | Int"
  )

  // the found `DSL >: CDSL[Any]` doesn't constrain `Host` through the bound `DSL <: CDSL[Host]`
  def testUsingClauseTypeParameterInBoundOfOtherAboveLowerBound(): Unit = doTest(
    anyDSLPrelude +
      s"""
         |def viaBound[Host, DSL <: CDSL[Host]](host: Host)(using dsl: DSL): Host = host
         |${START}viaBound(new Foo)$END
         |//Any
         |""".stripMargin,
    failIfNoAnnotatorErrorsInFileIfTestIsSupposedToFail = false
  )

  // The type parameters of a conversion, which its implicit clauses refer to, are instantiated by the arguments of
  // the member before the search (see `keepsConversionTypeParametersOpen` in `ImplicitCollector`), while the compiler
  // does so only, if the search without them fails, e.g. as ambiguous. Here it doesn't: `U` isn't instantiated before
  // the search, which constrains it to `U >: Int`, and the member adds `U >: String`, while the plugin instantiates
  // `U` to `String` and finds no `Tag[String]`, `conv[Int, Int | String](box)(given_Tag_Int).putB("")`
  def testImplicitConversionUsingClauseConstrainsTypeParameterNotInReceiverHighlighting(): Unit = checkTextHasNoErrors(
    """
      |class Box[+A]
      |class Inv2[A, B] { def putA(a: A): A = a; def putB(b: B): B = b }
      |trait Tag[+X]
      |given Tag[Int] = ???
      |def box: Box[Int] = ???
      |implicit def conv[T, U](x: Box[T])(using Tag[U]): Inv2[T, U] = new Inv2[T, U]
      |val r = box.putB("")
      |""".stripMargin
  )

  // The type parameters of a conversion, which occur only covariantly in its result type, are instantiated before
  // the member is selected, while the plugin infers those without bounds from the arguments of the member, see
  // `update` in `ExtensionConversionHelper`, `toCovOps[Nothing](new Ctx()).first(List(""))`, which is a type
  // mismatch for `""`
  def testImplicitConversionUnboundedCovariantTypeParameterNotFromMemberArgument(): Unit = doEquivalenceTest(
    s"""
       |class Ctx
       |class CovOps[+R] { def first(xs: List[R]): R = ??? }
       |implicit def toCovOps[R](c: Ctx): CovOps[R] = new CovOps[R]
       |${START}Ctx().first(List(""))$END
       |""".stripMargin,
    "Nothing"
  )

  // A literal type isn't widened, if the upper bound of the type parameter is another type parameter, e.g. `B <: A`,
  // `q[Int, Int](1).put(1)`
  def testInvocationQualifierTypeParameterInBoundOfInvariantLiteral(): Unit = doTest(
    s"""
       |class Inv[B] { def put(b: B): B = b }
       |def q[A <: AnyVal, B <: A](x: Int): Inv[B] = new Inv[B]
       |${START}q(1).put(1)$END
       |//Int
       |""".stripMargin,
    failIfNoAnnotatorErrorsInFileIfTestIsSupposedToFail = false
  )
}

/**
 * The parameter type `B` of the function literal in `foldLeft[B](z: B)(op: (B, A) => B)` is instantiated, before
 * the function literal is typed. Since Scala 3.4 the instance type is "improved", when the type parameter appears
 * invariantly in the expected type of the function literal: a singleton type or a reference to a module class is
 * widened to its parents, `Nothing` in covariant positions is replaced by a fresh type variable, see
 * `IsFullyDefinedAccumulator.improve` in dotty. So `B` is instantiated to `Option[?X]` rather than `None.type`.
 */
class Scala3FoldLeftImprovedInstantiationTest extends DeferredTypeParameterInstantiationTestBase {
  override protected def supportedIn(version: ScalaVersion): Boolean =
    version >= LatestScalaVersions.Scala_3_4

  def testFoldLeftNone(): Unit = doTest(
    prelude +
      s"""
         |${START}lst.foldLeft(None)((acc, x) => Some(x))$END
         |//Option[Int]
         |""".stripMargin
  )

  def testFoldLeftNoneHighlighting(): Unit = checkTextHasNoErrors(
    prelude +
      """
        |val r: Option[Int] = lst.foldLeft(None)((acc, x) => Some(x))
        |""".stripMargin
  )

  def testFoldLeftNoneUsingAccumulator(): Unit = doTest(
    prelude +
      s"""
         |${START}lst.foldLeft(None)((acc, x) => acc.orElse(Some(x)))$END
         |//Option[Int]
         |""".stripMargin
  )

  def testFoldLeftNilUsingAccumulatorHighlighting(): Unit = checkTextHasNoErrors(
    prelude +
      """
        |val r1: List[String] = lst.foldLeft(Nil)((acc, x) => acc :+ x.toString)
        |val r2 = lst.foldLeft(Nil)((acc, x) => x :: acc).map(_ + 1)
        |""".stripMargin
  )

  def testFoldLeftNil(): Unit = doTest(
    prelude +
      s"""
         |${START}lst.foldLeft(Nil)((acc, x) => x :: acc)$END
         |//List[Int]
         |""".stripMargin
  )

  def testFoldRightNone(): Unit = doTest(
    prelude +
      s"""
         |${START}lst.foldRight(None)((x, acc) => Some(x))$END
         |//Option[Int]
         |""".stripMargin
  )
}

/**
 * Before Scala 3.4 `B` in `foldLeft[B](z: B)(op: (B, A) => B)` is instantiated to the singleton type `None.type`.
 */
class Scala33FoldLeftInstantiationTest extends DeferredTypeParameterInstantiationTestBase {
  override protected def supportedIn(version: ScalaVersion): Boolean =
    version.languageLevel == LatestScalaVersions.Scala_3_3.languageLevel

  def testFoldLeftNone(): Unit = assertErrorsText(
    prelude +
      """
        |lst.foldLeft(None)((acc, x) => Some(x))
        |""".stripMargin,
    """Error(Some(x),Expression of type Some[Int] doesn't conform to expected type None.type)"""
  )

  def testOptionFoldNone(): Unit = doTest(
    prelude +
      s"""
         |${START}opt.fold(None)(x => Some(x))$END
         |//Option[Int]
         |""".stripMargin
  )
}

class Scala2TypeParameterInstantiationAfterEachClauseTest extends TypeInferenceTestBase {
  override protected def supportedIn(version: ScalaVersion): Boolean =
    version.isScala2

  def testTwoClauses(): Unit = assertErrorsText(
    """
      |object Test {
      |  def foo[A](a: A)(b: A): A = a
      |  foo(1)("")
      |}
      |""".stripMargin,
    """Error("",Type mismatch, expected: Int, actual: String)"""
  )

  def testUpperBoundFromPreviousClause(): Unit = doTest(
    s"""
       |object Test {
       |  class Contra[-A]
       |  def bar[A](c: Contra[A])(a: A): A = a
       |  ${START}bar(new Contra[CharSequence])("")$END
       |}
       |//CharSequence
       |""".stripMargin
  )

  def testCovariantFromPreviousClause(): Unit = assertErrorsText(
    """
      |object Test {
      |  class Co[+A]
      |  def bar[A](c: Co[A])(a: A): A = a
      |  bar(new Co[Int])("")
      |}
      |""".stripMargin,
    """Error("",Type mismatch, expected: Int, actual: String)"""
  )

  def testOptionFoldNone(): Unit = assertErrorsText(
    """
      |object Test {
      |  val opt: Option[Int] = Some(1)
      |  opt.fold(None)(x => Some(x))
      |}
      |""".stripMargin,
    """Error(Some(x),Expression of type Some[Int] doesn't conform to expected type None.type)"""
  )

  def testExpectedTypeDisregardedForResultConversion(): Unit = checkTextHasNoErrors(
    """
      |object Test {
      |  class Meters(val v: Int)
      |  implicit def int2Meters(i: Int): Meters = new Meters(i)
      |  val g: Meters = Option(1).getOrElse(???)
      |}
      |""".stripMargin
  )

  private val implicitClausePrelude =
    """
      |  class Box[+A]
      |  class Inv[A] { def put(a: A): A = a }
      |  trait Unrelated
      |  implicit val unrelated: Unrelated = new Unrelated {}
      |  def box: Box[Int] = new Box[Int]
      |""".stripMargin

  // the qualifier of a selection is instantiated after its implicit clause, `inv2[Int](1)(unrelated).put("")`
  def testInvocationQualifierImplicitClause(): Unit = assertErrorsText(
    "object Test {" + implicitClausePrelude +
      """
        |  def inv2[B](b: B)(implicit u: Unrelated): Inv[B] = new Inv[B]
        |  def r = inv2(1).put("")
        |}
        |""".stripMargin,
    """Error("",Type mismatch, expected: Int, actual: String)"""
  )

  // the implicit view is chosen before the member is applied, `conv[Int](box)(unrelated).put("")`
  def testImplicitConversionImplicitClause(): Unit = assertErrorsText(
    "object Test {" + implicitClausePrelude +
      """
        |  implicit def conv[T](x: Box[T])(implicit u: Unrelated): Inv[T] = new Inv[T]
        |  def r = box.put("")
        |}
        |""".stripMargin,
    """Error("",Type mismatch, expected: Int, actual: String)"""
  )
}
