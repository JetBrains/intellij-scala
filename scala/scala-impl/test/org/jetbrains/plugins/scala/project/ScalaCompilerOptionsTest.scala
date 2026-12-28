package org.jetbrains.plugins.scala.project

import junit.framework.TestCase
import org.jetbrains.plugins.scala.ScalaVersion
import org.junit.Assert._

class ScalaCompilerOptionsTest extends TestCase {
  private def features(version: ScalaVersion, options: String*): ScalaFeatures =
    ScalaFeatures(version, ScalaCompilerOptions(options, version.languageLevel), hasMetaEnabled = false)

  def testScala2Source3Features(): Unit = {
    val actual = features(ScalaVersion.Latest.Scala_2_13.withMinor(14), "-Xsource:3", "-Xsource-features:unicode-escapes-raw")
    assertTrue(actual.isSource3)
    assertTrue(actual.noUnicodeEscapesInRawStrings)
  }

  def testSourceFutureArgumentForms(): Unit = {
    val version = ScalaVersion.Latest.Scala_3_3
    val expected = features(version, "-source:future", "-deprecation")
    assertTrue(expected.warnAboutDeprecatedInfixCallsEnabled)
    assertEquals(expected, features(version, "-source", "future", "-deprecation"))
    assertEquals(expected, features(version, "--source", "future", "--deprecation"))
  }

  def testKindProjectorOptionRename(): Unit = {
    val oldVersion = ScalaVersion.Latest.Scala_3_3
    val newVersion = ScalaVersion.Latest.Scala_3_5
    assertTrue(features(oldVersion, "-Ykind-projector:underscores").hasUnderscoreWildcardsDisabled)
    assertFalse(features(oldVersion, "-Xkind-projector:underscores").hasUnderscoreWildcardsDisabled)
    assertTrue(features(newVersion, "-Xkind-projector:underscores").hasUnderscoreWildcardsDisabled)
    assertFalse(features(newVersion, "-Ykind-projector:underscores").hasUnderscoreWildcardsDisabled)
    assertTrue(features(ScalaVersion.Latest.Scala_2_13, "-P:kind-projector:underscore-placeholders").hasUnderscoreWildcardsDisabled)
  }

  def testTrailingCommasSince2_12_2(): Unit = {
    assertFalse(features(ScalaVersion.Latest.Scala_2_11).hasTrailingCommasEnabled)
    assertFalse(features(ScalaVersion.Latest.Scala_2_12.withMinor(1)).hasTrailingCommasEnabled)
    assertTrue(features(ScalaVersion.Latest.Scala_2_12.withMinor(2)).hasTrailingCommasEnabled)
    assertTrue(features(ScalaVersion.Latest.Scala_2_13).hasTrailingCommasEnabled)
    assertTrue(features(ScalaVersion.Latest.Scala_3_3).hasTrailingCommasEnabled)
  }

  def testCombinedLanguageOptions(): Unit = {
    val options = new ScalaCompilerOptions(
      Seq("-language:strictEquality,experimental.captureChecking", "--language:experimental.namedTypeArguments"),
      ScalaLanguageLevel.Scala_3_9
    )
    assertTrue(options.Scala3.hasCaptureCheckingEnabled)
    assertTrue(options.Scala3.hasStrictEquality)
    assertTrue(options.Scala3.hasNamedTypeArguments)
  }

  def testExplicitNullsEnableCaptureCheckingParser(): Unit = {
    assertTrue(features(ScalaVersion.Latest.Scala_3_9, "-Yexplicit-nulls").`parses capture checking`)
  }

  def testRelaxedLambdaActivation(): Unit = {
    val option = "-language:strictEquality,experimental.relaxedLambdaSyntax"
    assertFalse(features(ScalaVersion.Latest.Scala_3_7, option).relaxedLambdaSyntaxEnabled)
    assertTrue(features(ScalaVersion.Latest.Scala_3_8, option).relaxedLambdaSyntaxEnabled)
    assertFalse(features(ScalaVersion.Latest.Scala_3_9, "-preview").relaxedLambdaSyntaxEnabled)
    assertFalse(features(ScalaVersion.Latest.Scala_3_10).relaxedLambdaSyntaxEnabled)
    assertTrue(features(ScalaVersion.Latest.Scala_3_10, "-preview").relaxedLambdaSyntaxEnabled)
    val optedIn = features(ScalaVersion.Latest.Scala_3_10, option)
    assertTrue(optedIn.relaxedLambdaSyntaxEnabled)
    assertEquals(optedIn, features(ScalaVersion.Latest.Scala_3_10, "-language", "strictEquality,experimental.relaxedLambdaSyntax"))
    assertTrue(features(ScalaVersion.fromString("3.11.0").get).relaxedLambdaSyntaxEnabled)
  }

  def testUnknownAndIncompleteOptionsDoNotFailProduction(): Unit = {
    val actual = features(ScalaVersion.Latest.Scala_3_10, "-unknown-option", "-source", "-preview")
    // enabled by -preview in 3.10
    assertTrue(actual.relaxedLambdaSyntaxEnabled)
    assertFalse(actual.warnAboutDeprecatedInfixCallsEnabled)
  }
}
