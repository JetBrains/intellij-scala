package org.jetbrains.plugins.scala.project

import com.intellij.lang.Language
import com.intellij.openapi.util.Key
import com.intellij.psi.PsiFile
import org.jetbrains.plugins.scala.{Scala3Language, ScalaVersion}

/**
 * All features of the language in some context (e.g. a module or a file): the [[ScalaParsingFeatures]],
 * and the features that only matter after parsing (for PSI, annotators, inspections, ...).
 * They depend on the version of the Scala compiler and on compiler options.
 *
 * Only the parsing features can be stored and sent, see [[onlyParsingFeatures]]. Where nothing but those is known
 * (e.g. on a frontend in split mode), the other features are as without compiler options, see [[ScalaFeatures.ofParsingFeatures]].
 *
 * @param source3Options the options of Scala 2 for the compatibility with Scala 3 (`-Xsource:3`, `-Xsource-features`)
 * @see [[ScalaParsingFeatures]]
 * @see [[ScalaVersion]]
 * @see [[ScalaLanguageLevel]]
 */
final case class ScalaFeatures private (
  private val parsingFeatures: SerializableScalaParsingFeatures,
  warnAboutDeprecatedInfixCallsEnabled: Boolean,
  `Scala 3 Irrefutable Patterns`: Boolean,
  source3Options: Source3Options,
) extends ScalaParsingFeatures {

  override def onlyParsingFeatures: SerializableScalaParsingFeatures = parsingFeatures

  override def languageLevel: ScalaLanguageLevel               = parsingFeatures.languageLevel
  override def isSource3: Boolean                              = parsingFeatures.isSource3
  override def hasMetaEnabled: Boolean                         = parsingFeatures.hasMetaEnabled
  override def hasTrailingCommasEnabled: Boolean               = parsingFeatures.hasTrailingCommasEnabled
  override def hasUnderscoreWildcardsDisabled: Boolean         = parsingFeatures.hasUnderscoreWildcardsDisabled
  override def indentationBasedSyntaxEnabled: Boolean          = parsingFeatures.indentationBasedSyntaxEnabled
  override def relaxedLambdaSyntaxEnabled: Boolean             = parsingFeatures.relaxedLambdaSyntaxEnabled
  override def `& instead of with`: Boolean                    = parsingFeatures.`& instead of with`
  override def `Scala 3 vararg splice syntax`: Boolean         = parsingFeatures.`Scala 3 vararg splice syntax`
  override def `Scala 3 wildcard imports`: Boolean             = parsingFeatures.`Scala 3 wildcard imports`
  override def `Scala 3 wildcard imports in selector`: Boolean = parsingFeatures.`Scala 3 wildcard imports in selector`
  override def `Scala 3 renaming imports`: Boolean             = parsingFeatures.`Scala 3 renaming imports`
  override def `soft keywords open and infix`: Boolean         = parsingFeatures.`soft keywords open and infix`
  override def `leading infix operator`: Boolean               = parsingFeatures.`leading infix operator`
  override def `? as wildcard marker`: Boolean                 = parsingFeatures.`? as wildcard marker`
  override def `case in pattern bindings`: Boolean             = parsingFeatures.`case in pattern bindings`
  override def `optional braces for method arguments`: Boolean = parsingFeatures.`optional braces for method arguments`
  override def `named tuples`: Boolean                         = parsingFeatures.`named tuples`
  override def usingInArgumentsEnabled: Boolean                = parsingFeatures.usingInArgumentsEnabled
  override def `new context bounds and givens`: Boolean        = parsingFeatures.`new context bounds and givens`
  override def noUnicodeEscapesInRawStrings: Boolean           = parsingFeatures.noUnicodeEscapesInRawStrings
  override def supportsSpaceEscape(inInterpolation: Boolean): Boolean = parsingFeatures.supportsSpaceEscape(inInterpolation)
  override def `supports 'into' modifier`: Boolean             = parsingFeatures.`supports 'into' modifier`
  override def `parses capture checking`: Boolean              = parsingFeatures.`parses capture checking`
}

object ScalaFeatures {
  private val minorVersion6  = Version("6")
  private val minorVersion9  = Version("9")
  private val minorVersion10 = Version("10")
  private val minorVersion12 = Version("12")
  private val minorVersion14 = Version("14")
  private val minorVersion16 = Version("16")
  private val minorVersion18 = Version("18")

  private val ScalaVersion_2_12_2 = ScalaVersion.Latest.Scala_2_12.withMinor(2)

  /** `-Xsource:3` without any of the `-Xsource-features` */
  private val onlySource3: Source3Options = Source3Options.none.copy(isSource3Enabled = true)

  def apply(
    version: ScalaVersion,
    compilerOptions: ScalaCompilerOptions,
    hasMetaEnabled: Boolean,
  ): ScalaFeatures =
    custom(
      version = version,
      source3Options = compilerOptions.Scala2.source3Options,
      hasNoIndentFlag = compilerOptions.Scala3.hasNoIndentFlag,
      hasOldSyntaxFlag = compilerOptions.Scala3.hasOldSyntaxFlag,
      hasDeprecationFlag = compilerOptions.hasDeprecationFlag,
      hasSourceFutureFlag = compilerOptions.Scala3.hasSourceFutureFlag,
      hasMetaEnabled = hasMetaEnabled,
      hasUnderscoreWildcardsDisabled = compilerOptions.hasUnderscoreWildcardsDisabled,
      hasPreviewFlag = compilerOptions.Scala3.hasPreviewFlag,
      hasCaptureCheckingEnabled = compilerOptions.Scala3.hasCaptureCheckingEnabled,
      hasRelaxedLambdaSyntaxFlag = compilerOptions.Scala3.hasRelaxedLambdaSyntaxFlag,
    )

  /**
   * The features of a compiler version with the given compiler options.
   * The options themselves are not kept, only the features that follow from them.
   */
  def custom(
    version:                        ScalaVersion,
    source3Options:                 Source3Options = Source3Options.none,
    hasNoIndentFlag:                Boolean = false,
    hasOldSyntaxFlag:               Boolean = false,
    hasDeprecationFlag:             Boolean = false,
    hasSourceFutureFlag:            Boolean = false,
    hasMetaEnabled:                 Boolean = false,
    hasUnderscoreWildcardsDisabled: Boolean = false,
    hasPreviewFlag:                 Boolean = false,
    hasCaptureCheckingEnabled:      Boolean = false,
    hasRelaxedLambdaSyntaxFlag:     Boolean = false,
  ): ScalaFeatures = {
    val languageLevel = version.languageLevel
    val isScala3 = languageLevel.isScala3
    val isSource3 = source3Options.isSource3Enabled

    val parsingFeatures = SerializableScalaParsingFeatures.create(
      languageLevel = languageLevel,
      isSource3 = isSource3,
      hasMetaEnabled = hasMetaEnabled,
      hasTrailingCommasEnabled = version >= ScalaVersion_2_12_2,
      hasUnderscoreWildcardsDisabled = hasUnderscoreWildcardsDisabled,
      // http://dotty.epfl.ch/docs/reference/other-new-features/indentation.html
      // Significant indentation is enabled by default.
      // It can be turned off by giving any of the options -no-indent, -old-syntax and -language:Scala2
      // (NOTE: looks like -language:Scala2 doesn't affect anything in the compiler)
      indentationBasedSyntaxEnabled = isScala3 && !(hasNoIndentFlag || hasOldSyntaxFlag),
      relaxedLambdaSyntaxEnabled =
        languageLevel >= ScalaLanguageLevel.Scala_3_11 ||
          (languageLevel >= ScalaLanguageLevel.Scala_3_10 && hasPreviewFlag) ||
          (languageLevel >= ScalaLanguageLevel.Scala_3_8 && hasRelaxedLambdaSyntaxFlag),
      `in >= 2.12.14 or 2.13.6 with -XSource:3 or 3` =
        forMinorVersion(version, isScala3, _ >= minorVersion14 && isSource3, _ >= minorVersion6 && isSource3),
      `in >= 2.12.15 or 2.13.7 with -XSource:3 or 3` =
        forMinorVersion(version, isScala3, _ > minorVersion14 && isSource3, _ > minorVersion6 && isSource3),
      `in >= 2.12.15 or 2.13.7 or 3` =
        forMinorVersion(version, isScala3, _ > minorVersion14, _ > minorVersion6),
      `in >= 2.12.16 or 2.13.9 or 3` =
        forMinorVersion(version, isScala3, _ >= minorVersion16, _ >= minorVersion9),
      usingInArgumentsEnabled =
        forMinorVersion(version, isScala3, _ >= minorVersion18, _ >= minorVersion12),
      noUnicodeEscapesInRawStrings =
        forMinorVersion(version, isScala3, _ => false, _ >= minorVersion14 && isSource3 && source3Options.unicodeEscapesRaw),
      hasLtsSpaceEscape =
        languageLevel == ScalaLanguageLevel.Scala_3_3 && version.minorVersion >= minorVersion10,
      // stabilized in 3.9, before that it was a preview feature (since 3.7)
      `supports 'into' modifier` =
        languageLevel >= ScalaLanguageLevel.Scala_3_9 ||
          (hasPreviewFlag && languageLevel >= ScalaLanguageLevel.Scala_3_7),
      `parses capture checking` = hasCaptureCheckingEnabled,
    )

    new ScalaFeatures(
      parsingFeatures = parsingFeatures,
      warnAboutDeprecatedInfixCallsEnabled = isScala3 && hasDeprecationFlag && hasSourceFutureFlag,
      //SCL-22468
      `Scala 3 Irrefutable Patterns` = hasSourceFutureFlag || languageLevel >= ScalaLanguageLevel.Scala_3_4,
      source3Options = source3Options,
    )
  }

  def onlyByVersion(version: ScalaVersion): ScalaFeatures =
    custom(version)

  /**
   * For where only the parsing features are known: the other features are as without compiler options.
   */
  def ofParsingFeatures(features: ScalaParsingFeatures): ScalaFeatures = features match {
    case all: ScalaFeatures => all
    case _ =>
      new ScalaFeatures(
        parsingFeatures = features.onlyParsingFeatures,
        warnAboutDeprecatedInfixCallsEnabled = false,
        `Scala 3 Irrefutable Patterns` = features.languageLevel >= ScalaLanguageLevel.Scala_3_4,
        source3Options = if (features.isSource3) onlySource3 else Source3Options.none,
      )
  }

  val defaultScala2: ScalaFeatures = onlyByVersion(ScalaVersion.Latest.Scala_2_13)
  val defaultScala3: ScalaFeatures = onlyByVersion(ScalaVersion.Latest.Scala_3)
  val default: ScalaFeatures = defaultScala2

  def defaultForLanguage(scalaLanguage: Language): ScalaFeatures =
    if (scalaLanguage == Scala3Language.INSTANCE)
      defaultScala3
    else
      default

  val `-Xsource:3 in 2.12.14 or 2.13.6`: ScalaFeatures =
    custom(ScalaVersion.Latest.Scala_2_13.withMinor(6), source3Options = onlySource3)

  val `-Xsource:3 in 2.12.15 or 2.13.7`: ScalaFeatures =
    custom(ScalaVersion.Latest.Scala_2_13.withMinor(7), source3Options = onlySource3)

  def forParserTests(version: ScalaVersion): ScalaFeatures =
    custom(version, hasMetaEnabled = true)

  private val CreatedWithScalaFeatures: Key[ScalaFeatures] =
    Key.create[ScalaFeatures]("created.with.scala.features")

  def getAttachedScalaFeatures(file: PsiFile): Option[ScalaFeatures] =
    Option(file.getUserData(CreatedWithScalaFeatures))

  def setAttachedScalaFeatures(file: PsiFile, features: ScalaFeatures): Unit =
    file.putUserData(CreatedWithScalaFeatures, features)

  private def forMinorVersion[T](version: ScalaVersion, default: T, in12: Version => T, in13: Version => T): T =
    version.languageLevel match {
      case ScalaLanguageLevel.Scala_2_12 => in12(version.minorVersion)
      case ScalaLanguageLevel.Scala_2_13 => in13(version.minorVersion)
      case _ => default
    }
}
