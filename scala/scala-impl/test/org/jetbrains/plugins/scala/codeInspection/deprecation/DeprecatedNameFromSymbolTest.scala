package org.jetbrains.plugins.scala.codeInspection.deprecation

import org.jetbrains.plugins.scala.annotator.ScalaHighlightingTestLike
import org.jetbrains.plugins.scala.util.runners.{MultipleScalaVersionsJUnit4Runner, RunWithScalaVersions, TestScalaVersion}
import org.junit.Test
import org.junit.runner.RunWith

/**
 * An old parameter name that `@deprecatedName` supplies as `Symbol("old")` (SCL-26679).
 * The expectations were checked against the compilers.
 *
 * @see [[https://github.com/scala/scala3/pull/27048]]
 */
abstract class DeprecatedNameFromSymbolTestBase extends ScalaDeprecationInspectionTestBase with ScalaHighlightingTestLike {
  // Not the deprecation of the annotation's constructor that takes a Symbol
  override protected val description: String = "Parameter name:"

  protected def assertOldNameIsDeprecated(declarations: String, oldName: String = "old"): Unit = {
    assertNoErrors(s"$declarations\nval result = f($oldName = 1)")
    checkTextHasError(s"$declarations\nval result = f($START$oldName$END = 1)")
  }

  protected def assertOldNameIsUnknown(declarations: String): Unit = {
    val code = s"$declarations\nval result = f(old = 1)"
    assertErrorsText(code,
      """Error(old,Cannot resolve symbol old)
        |""".stripMargin)
    checkTextHasNoErrors(code)
  }

  protected final val SymbolApplication =
    """def f(@deprecatedName(Symbol("old")) current: Int): Int = current"""

  protected final val SymbolApplyApplication =
    """def f(@deprecatedName(Symbol.apply("old")) current: Int): Int = current"""

  protected final val SymbolApplicationAndSince =
    """def f(@deprecatedName(Symbol("old"), "1.0") current: Int): Int = current"""

  protected final val SymbolApplicationInSecondParameter =
    """def f(@deprecatedName(Symbol("other")) first: Int = 1, @deprecatedName(Symbol("old")) second: Int = 2): Int = first + second"""

  protected final val SymbolApplicationInOverload =
    """def f(@deprecatedName(Symbol("old")) current: Int): Int = current
      |def f(other: String): String = other""".stripMargin

  protected final val QualifiedSymbolApplication =
    """def f(@deprecatedName(scala.Symbol("old")) current: Int): Int = current"""

  protected final val SymbolApplicationToNonLiteral =
    """def f(@deprecatedName(Symbol("old".trim)) current: Int): Int = current"""

  protected final val OtherApplication =
    """def Name(name: String): Symbol = Symbol(name)
      |def f(@deprecatedName(Name("old")) current: Int): Int = current""".stripMargin

  // Of several annotations, the Scala 3 compilers read the last one, and the Scala 2 compilers the first one
  protected final val SeveralAnnotations =
    """def f(@deprecatedName(Symbol("first")) @deprecatedName(Symbol("second")) @deprecatedName(Symbol("old")) current: Int): Int = current"""

  protected final val SeveralAnnotationsInReverse =
    """def f(@deprecatedName(Symbol("old")) @deprecatedName(Symbol("second")) @deprecatedName(Symbol("last")) current: Int): Int = current"""

  protected final val StringLiteralBeforeSymbolApplication =
    """def f(@deprecatedName("old") @deprecatedName(Symbol("other")) current: Int): Int = current"""

  protected final val SymbolApplicationBeforeStringLiteral =
    """def f(@deprecatedName(Symbol("old")) @deprecatedName("other") current: Int): Int = current"""

  protected def assertCurrentNameIsDeprecated(declarations: String): Unit = {
    assertNoErrors(s"$declarations\nval result = f(current = 1)")
    checkTextHasError(s"$declarations\nval result = f(${START}current$END = 1)")
  }

  protected def assertCurrentNameIsNotDeprecated(declarations: String): Unit = {
    val code = s"$declarations\nval result = f(current = 1)"
    assertNoErrors(code)
    checkTextHasNoErrors(code)
  }

  @Test
  def testSymbolApplicationToNonLiteral(): Unit = assertOldNameIsUnknown(SymbolApplicationToNonLiteral)

  @Test
  def testOtherApplication(): Unit = assertOldNameIsUnknown(OtherApplication)
}

abstract class DeprecatedNameFromSymbolReadByCompilerTestBase extends DeprecatedNameFromSymbolTestBase {
  @Test
  def testCurrentNameIsNotDeprecated(): Unit = assertCurrentNameIsNotDeprecated(SymbolApplication)

  @Test
  def testSymbolApplication(): Unit = assertOldNameIsDeprecated(SymbolApplication)

  @Test
  def testSymbolApplyApplication(): Unit = assertOldNameIsDeprecated(SymbolApplyApplication)

  @Test
  def testSymbolApplicationAndSince(): Unit = assertOldNameIsDeprecated(SymbolApplicationAndSince)

  @Test
  def testSymbolApplicationInFirstParameter(): Unit =
    assertOldNameIsDeprecated(SymbolApplicationInSecondParameter, oldName = "other")

  @Test
  def testSymbolApplicationInSecondParameter(): Unit = assertOldNameIsDeprecated(SymbolApplicationInSecondParameter)

  @Test
  def testSymbolApplicationInOverload(): Unit = assertOldNameIsDeprecated(SymbolApplicationInOverload)
}

@RunWith(classOf[MultipleScalaVersionsJUnit4Runner])
@RunWithScalaVersions(Array(
  TestScalaVersion.Scala_3_3_10_RC1,
  TestScalaVersion.Scala_3_9_1_RC1,
  TestScalaVersion.Scala_3_10_1_RC1,
  TestScalaVersion.Scala_3_10,
))
class DeprecatedNameFromSymbolTest extends DeprecatedNameFromSymbolReadByCompilerTestBase {
  // The compiler rejects the annotation, and does not take a name from it
  @Test
  def testQualifiedSymbolApplication(): Unit = assertOldNameIsUnknown(QualifiedSymbolApplication)

  @Test
  def testLastOfSeveralAnnotations(): Unit = assertOldNameIsDeprecated(SeveralAnnotations)

  @Test
  def testFirstOfSeveralAnnotations(): Unit = assertOldNameIsUnknown(SeveralAnnotationsInReverse)

  @Test
  def testStringLiteralBeforeSymbolApplication(): Unit = assertOldNameIsUnknown(StringLiteralBeforeSymbolApplication)

  @Test
  def testSymbolApplicationAfterStringLiteral(): Unit =
    assertOldNameIsDeprecated(StringLiteralBeforeSymbolApplication, oldName = "other")
}

@RunWith(classOf[MultipleScalaVersionsJUnit4Runner])
@RunWithScalaVersions(Array(
  TestScalaVersion.Scala_2_12,
  TestScalaVersion.Scala_2_13,
))
class DeprecatedNameFromSymbolTest_Scala2 extends DeprecatedNameFromSymbolReadByCompilerTestBase {
  @Test
  def testQualifiedSymbolApplication(): Unit = assertOldNameIsDeprecated(QualifiedSymbolApplication)

  @Test
  def testSymbolLiteral(): Unit =
    assertOldNameIsDeprecated("""def f(@deprecatedName('old) current: Int): Int = current""")

  @Test
  def testFirstOfSeveralAnnotations(): Unit = assertOldNameIsDeprecated(SeveralAnnotationsInReverse)

  @Test
  def testLastOfSeveralAnnotations(): Unit = assertOldNameIsUnknown(SeveralAnnotations)
}

@RunWith(classOf[MultipleScalaVersionsJUnit4Runner])
@RunWithScalaVersions(Array(
  TestScalaVersion.Scala_3_3,
  TestScalaVersion.Scala_3_8,
))
class DeprecatedNameFromSymbolOlderCompilersTest extends DeprecatedNameFromSymbolTestBase {
  @Test
  def testStringLiteral(): Unit =
    assertOldNameIsDeprecated("""def f(@deprecatedName("old") current: Int): Int = current""")

  @Test
  def testSymbolApplication(): Unit = assertOldNameIsUnknown(SymbolApplication)

  @Test
  def testSymbolApplyApplication(): Unit = assertOldNameIsUnknown(SymbolApplyApplication)

  @Test
  def testSymbolApplicationAndSince(): Unit = assertOldNameIsUnknown(SymbolApplicationAndSince)

  @Test
  def testSymbolApplicationInSecondParameter(): Unit = assertOldNameIsUnknown(SymbolApplicationInSecondParameter)

  @Test
  def testQualifiedSymbolApplication(): Unit = assertOldNameIsUnknown(QualifiedSymbolApplication)

  // An annotation from which the compiler takes no name deprecates the name of the parameter
  @Test
  def testCurrentNameIsDeprecated(): Unit = assertCurrentNameIsDeprecated(SymbolApplication)

  @Test
  def testCurrentNameIsDeprecatedByQualifiedSymbolApplication(): Unit =
    assertCurrentNameIsDeprecated(QualifiedSymbolApplication)

  @Test
  def testCurrentNameIsNotDeprecatedByStringLiteral(): Unit =
    assertCurrentNameIsNotDeprecated("""def f(@deprecatedName("old") current: Int): Int = current""")

  // The last annotation is the one that counts, and its name is not read
  @Test
  def testStringLiteralBeforeSymbolApplication(): Unit = assertOldNameIsUnknown(StringLiteralBeforeSymbolApplication)

  @Test
  def testSymbolApplicationBeforeStringLiteral(): Unit = assertOldNameIsUnknown(SymbolApplicationBeforeStringLiteral)

  @Test
  def testStringLiteralAfterSymbolApplication(): Unit =
    assertOldNameIsDeprecated(SymbolApplicationBeforeStringLiteral, oldName = "other")
}
