package org.jetbrains.plugins.scala.util

import junit.framework.TestCase
import org.jetbrains.plugins.scala.ScalaVersion
import org.jetbrains.plugins.scala.project.ScalaFeatures
import org.junit.Assert._

class ImportedScalaTestOptionsTest extends TestCase {
  private val version = ScalaVersion.Latest.Scala_3_10

  private def features(text: String): ScalaFeatures = ImportedScalaTestOptions.featuresFromSource(text, version)

  private def optionError(text: String): AssertionError =
    assertThrows(classOf[AssertionError], () => features(text))

  def testNoOptionsPreservesDefaults(): Unit = {
    assertEquals(ScalaFeatures.forParserTests(version), features("val x = 1"))
  }

  def testPreviewFlagIsScopedToFile(): Unit = {
    assertTrue(features("//> using options -preview\nval x = 1").relaxedLambdaSyntaxEnabled)
    assertFalse(features("val x = 1").relaxedLambdaSyntaxEnabled)
  }

  def testQuotedOptionsAndMultipleDirectives(): Unit = {
    val actual = features(
      """//> using options "-preview", `-no-indent` // -old-syntax
        |//> using option -deprecation
        |//> using scalacOptions -source future
        |//> using scalacOption -Xkind-projector:underscores
        |val x = 1
        |""".stripMargin
    )
    assertTrue(actual.relaxedLambdaSyntaxEnabled)
    assertFalse(actual.indentationBasedSyntaxEnabled)
    assertTrue(actual.warnAboutDeprecatedInfixCallsEnabled)
    assertTrue(actual.hasUnderscoreWildcardsDisabled)
  }

  def testIgnoresOtherDirectivesCommentsAndStrings(): Unit = {
    val text = """//> using dep "-preview"
                 |// using options -preview
                 |// ordinary comment: //> using options -preview
                 |/*
                 |//> using options -preview
                 |*/
                 |val text = <quotes>
                 |//> using options -preview
                 |<quotes>
                 |//> using options -Werror // -preview
                 |""".stripMargin.replace("<quotes>", "\"\"\"")
    assertEquals(ScalaFeatures.forParserTests(version), features(text))
  }

  def testOldSyntaxAndSourceFuture(): Unit = {
    val actual = features("//> using options -old-syntax --deprecation -source:future")
    assertFalse(actual.indentationBasedSyntaxEnabled)
    assertTrue(actual.warnAboutDeprecatedInfixCallsEnabled)
  }

  def testCaptureChecking(): Unit = {
    assertTrue(features("//> using options -language:experimental.captureChecking").`parses capture checking`)
    assertTrue(features("//> using options -Yexplicit-nulls").`parses capture checking`)
    assertFalse(features("//> using options -Werror").`parses capture checking`)
  }

  def testRelaxedLambdaLanguageOption(): Unit =
    assertTrue(features("//> using options -language:experimental.relaxedLambdaSyntax").relaxedLambdaSyntaxEnabled)

  def testKindProjectorOptionDependsOnVersion(): Unit = {
    val oldVersion = ScalaVersion.Latest.Scala_3_3
    assertTrue(ImportedScalaTestOptions.featuresFromSource("//> using options -Ykind-projector:underscores", oldVersion).hasUnderscoreWildcardsDisabled)
    assertFalse(ImportedScalaTestOptions.featuresFromSource("//> using options -Xkind-projector:underscores", oldVersion).hasUnderscoreWildcardsDisabled)
  }

  def testUnknownOptionsAreReportedTogether(): Unit = {
    val error = optionError(
      """//> using options -preview -new-feature
        |//> using options -Wnew-warning -Ynew-parser-option
        |""".stripMargin
    )
    assertTrue(error.getMessage.contains("-new-feature, -Wnew-warning, -Ynew-parser-option"))
  }

  def testUnknownFeatureValuesAreRejected(): Unit = {
    for (option <- Seq("-language:experimental.newFeature", "-Xkind-projector:newMode", "-source:newMode", "-source newMode")) {
      val error = optionError(s"//> using options $option")
      assertTrue(error.getMessage.contains("Unhandled compiler options"))
    }
  }

  def testMissingSourceArgumentIsRejected(): Unit = {
    val error = optionError("//> using options -source")
    assertTrue(error.getMessage.contains("Missing argument for compiler option -source"))
  }

  def testCommaSeparatedCompilerArguments(): Unit = {
    val actual = features(
      """//> using options -language:dynamics,experimental.captureChecking
        |//> using options -Yimports:scala,java.lang,scala.Predef
        |//> using options -opt -opt-inline:**,!java.**
        |""".stripMargin
    )
    assertTrue(actual.`parses capture checking`)
    val error = optionError("//> using options -language:dynamics,experimental.newFeature")
    assertTrue(error.getMessage.contains("-language:dynamics,experimental.newFeature"))
  }

  def testQuotedDiagnosticArgumentIsNotAFeatureFlag(): Unit = {
    val actual = features("""//> using options "-Wconf:msg=mention of -new-feature:s" -Werror""")
    assertEquals(ScalaFeatures.forParserTests(version), actual)
  }

  def testCompilerOptionsPreserveResolverOptions(): Unit = {
    val options = ImportedScalaTestOptions.compilerOptions(
      """//> using options -source future -Yimports:scala,java.lang,scala.Predef
        |//> using options -Werror
        |""".stripMargin
    )
    assertEquals(Seq("-source:future", "-Yimports:scala,java.lang,scala.Predef", "-Werror"), options)
  }

  def testCompilerOptionsAreCombinedInSourceOrder(): Unit = {
    val options = ImportedScalaTestOptions.compilerOptions(Seq(
      "//> using options -source 3.3 -Werror",
      "class NoDirectives",
      "//> using options -source future -Werror"
    ))
    assertEquals(Seq("-source:3.3", "-Werror", "-source:future", "-Werror"), options)
  }
}
