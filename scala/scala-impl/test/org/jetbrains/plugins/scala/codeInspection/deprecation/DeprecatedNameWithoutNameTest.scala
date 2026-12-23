package org.jetbrains.plugins.scala.codeInspection.deprecation

import org.jetbrains.plugins.scala.annotator.ScalaHighlightingTestLike
import org.jetbrains.plugins.scala.util.runners.{MultipleScalaVersionsJUnit4Runner, RunWithScalaVersions, TestScalaVersion}
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A `@deprecatedName` that gives no old name deprecates the name of the parameter itself:
 * the compilers warn "naming parameter current is deprecated" (SCL-26679).
 * The expectations were checked against the compilers.
 */
abstract class DeprecatedNameWithoutNameTestBase extends ScalaDeprecationInspectionTestBase with ScalaHighlightingTestLike {
  // Not the deprecation of the annotation's constructor that takes a Symbol
  override protected val description: String = "Parameter name:"

  protected def assertCurrentNameIsDeprecated(declarations: String, call: String = "f"): Unit = {
    assertNoErrors(s"$declarations\nval result = $call(current = 1)")
    checkTextHasError(s"$declarations\nval result = $call(${START}current$END = 1)")
  }

  protected def assertNoNameIsDeprecated(declarations: String, usage: String): Unit = {
    val code = s"$declarations\nval result = $usage"
    assertNoErrors(code)
    checkTextHasNoErrors(code)
  }

  protected def assertOldNameIsDeprecated(declarations: String): Unit = {
    assertNoErrors(s"$declarations\nval result = f(old = 1)")
    checkTextHasError(s"$declarations\nval result = f(${START}old$END = 1)")
  }

  protected final val EmptyArguments =
    """def f(@deprecatedName() current: Int): Int = current"""

  @Test
  def testEmptyArguments(): Unit = assertCurrentNameIsDeprecated(EmptyArguments)

  @Test
  def testNoArguments(): Unit =
    assertCurrentNameIsDeprecated("""def f(@deprecatedName current: Int): Int = current""")

  @Test
  def testSinceOnly(): Unit =
    assertCurrentNameIsDeprecated("""def f(@deprecatedName(since = "1.0") current: Int): Int = current""")

  @Test
  def testNameOfParameter(): Unit =
    assertCurrentNameIsDeprecated("""def f(@deprecatedName(Symbol("current")) current: Int): Int = current""")

  @Test
  def testNoNameText(): Unit =
    assertCurrentNameIsDeprecated("""def f(@deprecatedName(Symbol("<none>")) current: Int): Int = current""")

  @Test
  def testClassParameter(): Unit =
    assertCurrentNameIsDeprecated("""class K(@deprecatedName() val current: Int)""", call = "new K")

  @Test
  def testSecondParameter(): Unit =
    assertCurrentNameIsDeprecated("""def f(other: Int = 1, @deprecatedName() current: Int): Int = other + current""")

  @Test
  def testPositionalArgument(): Unit = assertNoNameIsDeprecated(EmptyArguments, "f(1)")

  @Test
  def testOtherParameter(): Unit = assertNoNameIsDeprecated(
    """def f(@deprecatedName() current: Int, other: Int): Int = current + other""",
    "f(1, other = 2)"
  )

  @Test
  def testWithoutAnnotation(): Unit = assertNoNameIsDeprecated(
    """def f(current: Int): Int = current""",
    "f(current = 1)"
  )

  // The text of a Scala 2 class file has the annotation without its arguments, which says nothing about the name
  @Test
  def testParameterOfLibrary(): Unit = assertNoNameIsDeprecated(
    """import scala.concurrent.{ExecutionContext, Future}""",
    "Future.fold(Seq.empty[Future[Int]])(0)(op = _ + _)(ExecutionContext.global)"
  )
}

@RunWith(classOf[MultipleScalaVersionsJUnit4Runner])
@RunWithScalaVersions(Array(
  TestScalaVersion.Scala_3_3,
  TestScalaVersion.Scala_3_9,
  TestScalaVersion.Scala_3_10,
))
class DeprecatedNameWithoutNameTest extends DeprecatedNameWithoutNameTestBase {
  @Test
  def testNameOfParameterAsString(): Unit =
    assertCurrentNameIsDeprecated("""def f(@deprecatedName("current") current: Int): Int = current""")

  @Test
  def testNoNameTextAsString(): Unit =
    assertCurrentNameIsDeprecated("""def f(@deprecatedName("<none>") current: Int): Int = current""")

  @Test
  def testEmptyName(): Unit = assertNoNameIsDeprecated(
    """def f(@deprecatedName("") current: Int): Int = current""",
    "f(current = 1)"
  )

  @Test
  def testOldName(): Unit = assertNoNameIsDeprecated(
    """def f(@deprecatedName("old") current: Int): Int = current""",
    "f(current = 1)"
  )

  // Of several annotations, the Scala 3 compilers read the last one
  @Test
  def testWithoutNameAfterOldName(): Unit =
    assertCurrentNameIsDeprecated("""def f(@deprecatedName("old") @deprecatedName() current: Int): Int = current""")

  private final val WithoutNameBeforeOldName =
    """def f(@deprecatedName() @deprecatedName("old") current: Int): Int = current"""

  @Test
  def testWithoutNameBeforeOldName(): Unit = assertNoNameIsDeprecated(WithoutNameBeforeOldName, "f(current = 1)")

  @Test
  def testOldNameAfterWithoutName(): Unit = assertOldNameIsDeprecated(WithoutNameBeforeOldName)
}

@RunWith(classOf[MultipleScalaVersionsJUnit4Runner])
@RunWithScalaVersions(Array(
  TestScalaVersion.Scala_2_12,
  TestScalaVersion.Scala_2_13,
))
class DeprecatedNameWithoutNameTest_Scala2 extends DeprecatedNameWithoutNameTestBase {
  @Test
  def testOldName(): Unit = assertNoNameIsDeprecated(
    """def f(@deprecatedName(Symbol("old")) current: Int): Int = current""",
    "f(current = 1)"
  )

  // Of several annotations, the Scala 2 compilers read the first one
  @Test
  def testWithoutNameBeforeOldName(): Unit =
    assertCurrentNameIsDeprecated("""def f(@deprecatedName() @deprecatedName(Symbol("old")) current: Int): Int = current""")

  private final val WithoutNameAfterOldName =
    """def f(@deprecatedName(Symbol("old")) @deprecatedName() current: Int): Int = current"""

  @Test
  def testWithoutNameAfterOldName(): Unit = assertNoNameIsDeprecated(WithoutNameAfterOldName, "f(current = 1)")

  @Test
  def testOldNameBeforeWithoutName(): Unit = assertOldNameIsDeprecated(WithoutNameAfterOldName)
}
