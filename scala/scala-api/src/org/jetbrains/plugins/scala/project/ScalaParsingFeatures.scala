package org.jetbrains.plugins.scala.project

import com.intellij.openapi.util.Ref
import org.jetbrains.plugins.scala.util.BitMaskStorage

/**
 * The features of the language that affect how a file is lexed and parsed.
 * They depend on the version of the Scala compiler and on compiler options.<br>
 * For example, [[noUnicodeEscapesInRawStrings]] is enabled in Scala 3,
 * or since Scala 2.13.14 with the "-Xsource:3" and "-Xsource-features:unicode-escapes-raw" compiler options.
 *
 * The trait is required because [[org.jetbrains.plugins.scala.ScalaVersion]] or [[ScalaLanguageLevel]]
 * don't represent all the parser features. Some of them are enabled by compiler options.
 *
 * A file may be parsed where its module is not available (e.g. sources of a library, or a file on a frontend
 * in split mode), so these features can be stored and sent, see [[SerializableScalaParsingFeatures]].
 * The features that only matter after parsing are in [[ScalaFeatures]].
 *
 * @see [[ScalaFeatures]]
 * @see [[org.jetbrains.plugins.scala.ScalaVersion]]
 * @see [[ScalaLanguageLevel]]
 */
trait ScalaParsingFeatures extends Any {
  def languageLevel: ScalaLanguageLevel
  def isScala3: Boolean = languageLevel.isScala3

  /** Whether Scala 2 is compiled with `-Xsource:3` */
  def isSource3: Boolean

  def hasMetaEnabled: Boolean
  def hasTrailingCommasEnabled: Boolean
  def hasUnderscoreWildcardsDisabled: Boolean

  def indentationBasedSyntaxEnabled: Boolean

  // SIP-75
  def relaxedLambdaSyntaxEnabled: Boolean

  def `& instead of with`: Boolean
  def `Scala 3 vararg splice syntax`: Boolean
  // wildcards import are bugged in 2.12.14 and 2.13.6
  def `Scala 3 wildcard imports`: Boolean
  def `Scala 3 wildcard imports in selector`: Boolean
  def `Scala 3 renaming imports`: Boolean
  def `soft keywords open and infix`: Boolean
  def `leading infix operator`: Boolean
  def `? as wildcard marker`: Boolean
  def `case in pattern bindings`: Boolean
  def `optional braces for method arguments`: Boolean
  def `named tuples`: Boolean
  final def `general pattern matching with named fields `: Boolean = `named tuples`
  def usingInArgumentsEnabled: Boolean
  def `new context bounds and givens`: Boolean
  def noUnicodeEscapesInRawStrings: Boolean
  def supportsSpaceEscape(inInterpolation: Boolean): Boolean
  def `supports 'into' modifier`: Boolean
  def `parses capture checking`: Boolean

  /** These features in the form that can be stored and sent */
  def onlyParsingFeatures: SerializableScalaParsingFeatures
}

/**
 * [[ScalaParsingFeatures]] packed into an `Int`, which is what is stored for directories (see `ScalaFeaturePusher`)
 * and sent to a frontend (see [[ScalaFileFeaturesSync]]).
 *
 * It only contains the features themselves and not the compiler options they were computed from,
 * see [[ScalaFeatures.custom]] for that.
 *
 * @note it is lightweight, because every parsed Scala file gets its features
 */
final class SerializableScalaParsingFeatures private (private val bits: Int) extends AnyVal with ScalaParsingFeatures {
  import SerializableScalaParsingFeatures.Bits

  @inline
  private def `in >= 2.12.14 or 2.13.6 with -XSource:3 or 3`: Boolean =
    Bits.`in >= 2.12.14 or 2.13.6 with -XSource:3 or 3`.read(bits)

  @inline
  private def `in >= 2.12.15 or 2.13.7 with -XSource:3 or 3`: Boolean =
    Bits.`in >= 2.12.15 or 2.13.7 with -XSource:3 or 3`.read(bits)

  @inline
  private def `in >= 2.12.15 or 2.13.7 or 3`: Boolean =
    Bits.`in >= 2.12.15 or 2.13.7 or 3`.read(bits)

  @inline
  private def `in >= 2.12.16 or 2.13.9 or 3`: Boolean =
    Bits.`in >= 2.12.16 or 2.13.9 or 3`.read(bits)

  override def languageLevel: ScalaLanguageLevel = Bits.languageLevel.read(bits)
  override def isSource3: Boolean = Bits.isSource3.read(bits)

  override def hasMetaEnabled: Boolean = Bits.hasMetaEnabled.read(bits)
  override def hasTrailingCommasEnabled: Boolean = Bits.hasTrailingCommasEnabled.read(bits)
  override def hasUnderscoreWildcardsDisabled: Boolean = Bits.hasUnderscoreWildcardsDisabled.read(bits)

  override def indentationBasedSyntaxEnabled: Boolean = Bits.indentationBasedSyntaxEnabled.read(bits)

  override def relaxedLambdaSyntaxEnabled: Boolean = Bits.relaxedLambdaSyntaxEnabled.read(bits)

  override def `& instead of with`: Boolean = `in >= 2.12.14 or 2.13.6 with -XSource:3 or 3`
  override def `Scala 3 vararg splice syntax`: Boolean = `in >= 2.12.14 or 2.13.6 with -XSource:3 or 3`
  // wildcards import are bugged in 2.12.14 and 2.13.6
  override def `Scala 3 wildcard imports`: Boolean = `in >= 2.12.14 or 2.13.6 with -XSource:3 or 3`
  override def `Scala 3 wildcard imports in selector`: Boolean = `in >= 2.12.15 or 2.13.7 with -XSource:3 or 3`
  override def `Scala 3 renaming imports`: Boolean = `in >= 2.12.14 or 2.13.6 with -XSource:3 or 3`
  override def `soft keywords open and infix`: Boolean = `in >= 2.12.14 or 2.13.6 with -XSource:3 or 3`
  override def `leading infix operator`: Boolean = `in >= 2.12.14 or 2.13.6 with -XSource:3 or 3`
  override def `? as wildcard marker`: Boolean =
    `in >= 2.12.16 or 2.13.9 or 3` || `in >= 2.12.14 or 2.13.6 with -XSource:3 or 3`
  override def `case in pattern bindings`: Boolean =
    `in >= 2.12.15 or 2.13.7 or 3` || `in >= 2.12.14 or 2.13.6 with -XSource:3 or 3`

  override def `optional braces for method arguments`: Boolean =
    indentationBasedSyntaxEnabled && languageLevel >= ScalaLanguageLevel.Scala_3_3

  override def `named tuples`: Boolean =
    languageLevel >= ScalaLanguageLevel.Scala_3_5

  override def usingInArgumentsEnabled: Boolean = Bits.usingInArgumentsEnabled.read(bits)

  override def `new context bounds and givens`: Boolean =
    languageLevel >= ScalaLanguageLevel.Scala_3_6

  override def noUnicodeEscapesInRawStrings: Boolean = Bits.noUnicodeEscapesInRawStrings.read(bits)

  override def supportsSpaceEscape(inInterpolation: Boolean): Boolean =
    languageLevel >= ScalaLanguageLevel.Scala_3_10 ||
      (!inInterpolation && Bits.hasLtsSpaceEscape.read(bits))

  override def `supports 'into' modifier`: Boolean = Bits.`supports 'into' modifier`.read(bits)

  override def `parses capture checking`: Boolean = Bits.`parses capture checking`.read(bits)

  override def onlyParsingFeatures: SerializableScalaParsingFeatures = this

  def serializeToInt: Int = bits
}

object SerializableScalaParsingFeatures {

  def deserializeFromInt(bits: Int): SerializableScalaParsingFeatures = new SerializableScalaParsingFeatures(bits)

  /** Changes when the serialized form changes, so that values of another form are not read */
  def version: Int = Bits.version

  private[project] def create(
    languageLevel:                                  ScalaLanguageLevel,
    isSource3:                                      Boolean,
    hasMetaEnabled:                                 Boolean,
    hasTrailingCommasEnabled:                       Boolean,
    hasUnderscoreWildcardsDisabled:                 Boolean,
    indentationBasedSyntaxEnabled:                  Boolean,
    relaxedLambdaSyntaxEnabled:                     Boolean,
    `in >= 2.12.14 or 2.13.6 with -XSource:3 or 3`: Boolean,
    `in >= 2.12.15 or 2.13.7 with -XSource:3 or 3`: Boolean,
    `in >= 2.12.15 or 2.13.7 or 3`:                 Boolean,
    `in >= 2.12.16 or 2.13.9 or 3`:                 Boolean,
    usingInArgumentsEnabled:                        Boolean,
    noUnicodeEscapesInRawStrings:                   Boolean,
    hasLtsSpaceEscape:                              Boolean,
    `supports 'into' modifier`:                     Boolean,
    `parses capture checking`:                      Boolean,
  ): SerializableScalaParsingFeatures = {
    val bits = Ref.create[Int]

    Bits.languageLevel.write(bits, languageLevel)
    Bits.isSource3.write(bits, isSource3)
    Bits.hasMetaEnabled.write(bits, hasMetaEnabled)
    Bits.hasTrailingCommasEnabled.write(bits, hasTrailingCommasEnabled)
    Bits.hasUnderscoreWildcardsDisabled.write(bits, hasUnderscoreWildcardsDisabled)
    Bits.indentationBasedSyntaxEnabled.write(bits, indentationBasedSyntaxEnabled)
    Bits.relaxedLambdaSyntaxEnabled.write(bits, relaxedLambdaSyntaxEnabled)
    Bits.`in >= 2.12.14 or 2.13.6 with -XSource:3 or 3`.write(bits, `in >= 2.12.14 or 2.13.6 with -XSource:3 or 3`)
    Bits.`in >= 2.12.15 or 2.13.7 with -XSource:3 or 3`.write(bits, `in >= 2.12.15 or 2.13.7 with -XSource:3 or 3`)
    Bits.`in >= 2.12.15 or 2.13.7 or 3`.write(bits, `in >= 2.12.15 or 2.13.7 or 3`)
    Bits.`in >= 2.12.16 or 2.13.9 or 3`.write(bits, `in >= 2.12.16 or 2.13.9 or 3`)
    Bits.usingInArgumentsEnabled.write(bits, usingInArgumentsEnabled)
    Bits.noUnicodeEscapesInRawStrings.write(bits, noUnicodeEscapesInRawStrings)
    Bits.hasLtsSpaceEscape.write(bits, hasLtsSpaceEscape)
    Bits.`supports 'into' modifier`.write(bits, `supports 'into' modifier`)
    Bits.`parses capture checking`.write(bits, `parses capture checking`)

    new SerializableScalaParsingFeatures(bits.get())
  }

  //noinspection TypeAnnotation
  private object Bits extends BitMaskStorage {
    val languageLevel                  = jEnum[ScalaLanguageLevel]("languageLevel")
    val isSource3                      = bool("isSource3")
    val hasMetaEnabled                 = bool("hasMetaEnabled")
    val hasTrailingCommasEnabled       = bool("hasTrailingCommasEnabled")
    val hasUnderscoreWildcardsDisabled = bool("hasUnderscoreWildcardsDisabled")
    val indentationBasedSyntaxEnabled  = bool("indentationBasedSyntaxEnabled")
    val relaxedLambdaSyntaxEnabled     = bool("relaxedLambdaSyntaxEnabled")

    val `in >= 2.12.14 or 2.13.6 with -XSource:3 or 3` = bool("in >= 2.12.14 or 2.13.6 with -XSource:3 or 3")
    val `in >= 2.12.15 or 2.13.7 with -XSource:3 or 3` = bool("in >= 2.12.15 or 2.13.7 with -XSource:3 or 3")

    val `in >= 2.12.15 or 2.13.7 or 3` = bool("in >= 2.12.15 or 2.13.7 or 3")
    val `in >= 2.12.16 or 2.13.9 or 3` = bool("in >= 2.12.16 or 2.13.9 or 3")

    val usingInArgumentsEnabled      = bool("usingInArgumentsEnabled")
    val noUnicodeEscapesInRawStrings = bool("noUnicodeEscapesInRawStrings")
    val hasLtsSpaceEscape            = bool("hasLtsSpaceEscape")
    val `supports 'into' modifier`   = bool("supports 'into' modifier")
    val `parses capture checking`    = bool("parses capture checking")

    override val version: Int = finishAndMakeVersion()
  }
}
