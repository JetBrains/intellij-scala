package org.jetbrains.plugins.scala.util

import com.intellij.lexer.FlexAdapter
import org.jetbrains.plugins.scala.ScalaVersion
import org.jetbrains.plugins.scala.lang.lexer.ScalaLexer
import org.jetbrains.plugins.scala.project.{ScalaCompilerOptions, ScalaFeatures}
import org.jetbrains.plugins.scalaDirective.lang.lexer.ScalaDirectiveTokenTypes.{tDIRECTIVE_COMMA, tDIRECTIVE_KEY, tDIRECTIVE_VALUE}
import org.jetbrains.plugins.scalaDirective.lang.lexer._ScalaDirectiveLexer
import org.jetbrains.plugins.scalaDirective.lang.parser.ScalaDirectiveElementTypes.SCALA_DIRECTIVE
import org.jetbrains.plugins.scalaDirective.util.ScalaDirectiveValueKind

import scala.collection.mutable.ArrayBuffer

private[scala] object ImportedScalaTestOptions {
  private val parserOptions = Set(
    "-preview", "-no-indent", "-old-syntax", "-deprecation", "--deprecation",
    "-Xkind-projector:underscores", "-Ykind-projector:underscores", "-Yexplicit-nulls"
  )

  // These options control diagnostics, type checking, compiler checks, or code generation.
  // They do not require different ScalaFeatures for parsing.
  private val nonParserOptions = Set(
    "-Werror", "-Xfatal-warnings", "-Wall", "-nowarn", "-feature",
    "-Wnonunit-statement", "-Wunreasonable-catch", "-Wvalue-discard", "-Wsafe-init",
    "-Wunused:all", "-Wunused:imports", "-Wunused:patvars",
    "-Vprint:typer", "-Vprint:getters", "-explain-cyclic", "-Ydebug-cyclic",
    "-Xcheck-macros", "-Xjava-tasty", "-Ycheck:all", "-Ycheck:nullarify",
    "-Ystop-after:erasure", "-Ytest-pickler-check", "-Yno-deep-subtypes", "-Yno-deep-subtypes:false",
    "-experimental", "-Yno-experimental", "-Xkind-projector", "-Ykind-projector",
    "-Xmigration:2.9", "-rewrite", "-opt", "-release:8"
  )

  // Only 'future' currently affects ScalaFeatures; the compiler version still comes from the suite config.
  private val sourceModes = Set(
    "3.0-migration", "3.2", "3.3", "3.4", "3.4-migration", "3.5", "3.7", "future", "future-migration"
  )
  private val knownLanguageFeatures = Set(
    "dynamics", "experimental.captureChecking", "experimental.erasedDefinitions", "experimental.inlineTraits",
    "experimental.modularity", "experimental.relaxedLambdaSyntax", "experimental.specializedTraits"
  )

  def featuresFromSource(fileText: String, version: ScalaVersion): ScalaFeatures = {
    val defaults = ScalaFeatures.forParserTests(version)
    ScalaFeatures(
      version = version,
      compilerOptions = ScalaCompilerOptions(compilerOptions(fileText), version.languageLevel),
      hasMetaEnabled = defaults.hasMetaEnabled,
    )
  }

  def compilerOptions(fileText: String): Seq[String] = compilerOptions(Seq(fileText))

  def compilerOptions(fileTexts: Seq[String]): Seq[String] = validatedOptions(fileTexts.flatMap(readCompilerOptions))

  private def validatedOptions(options: Seq[String]): Seq[String] = {
    val normalized = ScalaCompilerOptions.normalize(options)
    val missingArguments = normalized.filter(Set("-source", "--source", "-language", "--language"))
    assert(missingArguments.isEmpty, s"Missing argument for compiler option ${missingArguments.mkString(", ")}")

    val unknown = normalized.filterNot { option =>
      parserOptions.contains(option) || nonParserOptions.contains(option) ||
        (option.startsWith("-source:") && sourceModes.contains(option.stripPrefix("-source:"))) ||
        (option.startsWith("--source:") && sourceModes.contains(option.stripPrefix("--source:"))) ||
        (option.startsWith("-language:") && option.stripPrefix("-language:").split(",", -1).forall(knownLanguageFeatures.contains)) ||
        (option.startsWith("--language:") && option.stripPrefix("--language:").split(",", -1).forall(knownLanguageFeatures.contains)) ||
        // Arguments here are warning filters, import paths, and inlining patterns, not language feature names.
        Seq("-Wconf:", "-Yimports:", "-opt-inline:").exists(prefix => option.startsWith(prefix) && option.length > prefix.length)
    }
    assert(unknown.isEmpty,
      s"Unhandled compiler options in imported Scala test: ${unknown.distinct.mkString(", ")}. " +
        "Handle their effect on parsing or resolving, or explicitly document why they need no special handling in ImportedScalaTestOptions.")
    normalized
  }

  private def readCompilerOptions(fileText: String): Seq[String] = {
    val options = ArrayBuffer.empty[String]
    val lexer = new ScalaLexer(true, null)
    lexer.start(fileText)
    while (lexer.getTokenType != null) {
      // Lex the Scala source first so directive-like text inside strings or block comments is ignored.
      if (lexer.getTokenType == SCALA_DIRECTIVE) {
        val directiveLexer = new FlexAdapter(new _ScalaDirectiveLexer(null))
        directiveLexer.start(lexer.getTokenText)
        var isOptions = false
        var previousValueEnd = -1
        var isUnquotedOption = false
        var appendNextValue = false
        while (directiveLexer.getTokenType != null) {
          val (value, kind) = ScalaDirectiveValueKind.extract(directiveLexer.getTokenText)
          directiveLexer.getTokenType match {
            case `tDIRECTIVE_KEY` =>
              isOptions = value == "options" || value == "option" || value == "scalacOptions" || value == "scalacOption"
            case `tDIRECTIVE_VALUE` if isOptions =>
              // Upstream also uses unquoted comma-separated compiler arguments, e.g. -Yimports:scala,java.lang.
              if (appendNextValue && directiveLexer.getTokenStart == previousValueEnd + 1 && kind == ScalaDirectiveValueKind.Plain)
                options(options.size - 1) += s",$value"
              else options += value
              previousValueEnd = directiveLexer.getTokenEnd
              isUnquotedOption = kind == ScalaDirectiveValueKind.Plain && options.last.startsWith("-") && options.last.contains(":")
              appendNextValue = false
            case `tDIRECTIVE_COMMA` if isOptions =>
              appendNextValue = isUnquotedOption && directiveLexer.getTokenStart == previousValueEnd
            case _ =>
              appendNextValue = false
              isUnquotedOption = false
          }
          directiveLexer.advance()
        }
      }
      lexer.advance()
    }
    options.toSeq
  }
}
