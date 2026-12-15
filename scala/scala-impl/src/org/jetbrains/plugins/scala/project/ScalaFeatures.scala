package org.jetbrains.plugins.scala.project

import com.intellij.lang.Language
import com.intellij.openapi.util.{Key, Ref}
import com.intellij.psi.{PsiElement, PsiFile}
import org.jetbrains.annotations.Nullable
import org.jetbrains.plugins.scala.{Scala3Language, ScalaVersion}
import org.jetbrains.plugins.scala.extensions.PsiFileExt
import org.jetbrains.plugins.scala.util.BitMaskStorage

import scala.language.implicitConversions

/**
 * The trait describes the features of the language that affect file parsing rules.
 * These features are calculated based on the combination of scala compiler version and scala compiler flags.<br>
 * For example [[noUnicodeEscapesInRawStrings]] is enabled in since Scala 3
 * OR since Scala 2.13.14 with "-Xsource:3" and "-Xsource-features:unicode-escapes-raw" compiler options.
 *
 * The trait is required because [[ScalaVersion]] or [[ScalaLanguageLevel]] doesn't represent all the parser features.
 * Some of them are enabled by the compiler options.
 *
 * @note the implementation is supposed to be lightweight because each Scala file is supposed to have attached scala features
 *
 * @see [[ScalaVersion]]
 * @see [[ScalaLanguageLevel]]
 *
 * @todo refactor (see SCL-23158)
 */
trait ScalaFeatures extends Any {
  def psiContext: Option[PsiElement]

  def languageLevel: ScalaLanguageLevel
  def isScala3: Boolean = languageLevel.isScala3
  def isSource3: Boolean
  def isSource3UnicodeEscapesRaw: Boolean //TODO: shouldn't be here, see SCL-23158

  def hasMetaEnabled: Boolean
  def hasTrailingCommasEnabled: Boolean
  def hasUnderscoreWildcardsDisabled: Boolean

  def indentationBasedSyntaxEnabled: Boolean
  def warnAboutDeprecatedInfixCallsEnabled: Boolean

  def hasPreviewFlag: Boolean

  // SIP-75
  def relaxedLambdaSyntaxEnabled: Boolean

  def `& instead of with`: Boolean
  def `Scala 3 vararg splice syntax`: Boolean
//   wildcards import are bugged in 2.12.14 and 2.13.6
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
}

object ScalaFeatures {
  // TODO: this will be refactored in 213.x
  final class SerializableScalaFeatures private[ScalaFeatures](private val bits: Int) extends AnyVal with ScalaFeatures {
    override def psiContext: Option[PsiElement] = None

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

    def languageLevel: ScalaLanguageLevel = Bits.languageLevel.read(bits)
    def isSource3: Boolean = Bits.isSource3.read(bits)
    def isSource3UnicodeEscapesRaw: Boolean = Bits.isSource3UnicodeEscapesRaw.read(bits)

    private def hasNoIndentFlag: Boolean = Bits.hasNoIndentFlag.read(bits)
    private def hasOldSyntaxFlag: Boolean = Bits.hasOldSyntaxFlag.read(bits)
    private def hasDeprecationFlag: Boolean = Bits.hasDeprecationFlag.read(bits)
    def hasSourceFutureFlag: Boolean = Bits.hasSourceFutureFlag.read(bits)
    def hasMetaEnabled: Boolean = Bits.hasMetaEnabled.read(bits)
    def hasTrailingCommasEnabled: Boolean = Bits.`in >= 2.12.2`.read(bits)
    def hasUnderscoreWildcardsDisabled: Boolean = Bits.hasUnderscoreWildcardsDisabled.read(bits)

    def indentationBasedSyntaxEnabled: Boolean = Bits.indentationBasedSyntaxEnabled.read(bits)
    def warnAboutDeprecatedInfixCallsEnabled: Boolean = Bits.warnAboutDeprecatedInfixCallsEnabled.read(bits)

    def hasPreviewFlag: Boolean = Bits.previewFlag.read(bits)

    def hasCaptureCheckingEnabled: Boolean = Bits.hasCaptureCheckingEnabled.read(bits)
    private def hasRelaxedLambdaSyntaxFlag: Boolean = Bits.hasRelaxedLambdaSyntaxFlag.read(bits)

    override def relaxedLambdaSyntaxEnabled: Boolean =
      languageLevel >= ScalaLanguageLevel.Scala_3_11 ||
        (languageLevel >= ScalaLanguageLevel.Scala_3_10 && hasPreviewFlag) ||
        (languageLevel >= ScalaLanguageLevel.Scala_3_8 && hasRelaxedLambdaSyntaxFlag)

    def `& instead of with`: Boolean = `in >= 2.12.14 or 2.13.6 with -XSource:3 or 3`
    def `Scala 3 vararg splice syntax`: Boolean = `in >= 2.12.14 or 2.13.6 with -XSource:3 or 3`
    // wildcards import are bugged in 2.12.14 and 2.13.6
    def `Scala 3 wildcard imports`: Boolean = `in >= 2.12.14 or 2.13.6 with -XSource:3 or 3`
    def `Scala 3 wildcard imports in selector`: Boolean = `in >= 2.12.15 or 2.13.7 with -XSource:3 or 3`
    def `Scala 3 renaming imports`: Boolean = `in >= 2.12.14 or 2.13.6 with -XSource:3 or 3`
    def `soft keywords open and infix`: Boolean = `in >= 2.12.14 or 2.13.6 with -XSource:3 or 3`
    def `leading infix operator`: Boolean = `in >= 2.12.14 or 2.13.6 with -XSource:3 or 3`
    def `? as wildcard marker`: Boolean =
      `in >= 2.12.16 or 2.13.9 or 3` || `in >= 2.12.14 or 2.13.6 with -XSource:3 or 3`
    def `case in pattern bindings`: Boolean =
      `in >= 2.12.15 or 2.13.7 or 3` || `in >= 2.12.14 or 2.13.6 with -XSource:3 or 3`
    def `parses capture checking`: Boolean =
      hasCaptureCheckingEnabled

    //SCL-22468
    def `Scala 3 Irrefutable Patterns`: Boolean =
      hasSourceFutureFlag || languageLevel >= ScalaLanguageLevel.Scala_3_4

    override def usingInArgumentsEnabled: Boolean = Bits.usingInArgumentsEnabled.read(bits)

    override def noUnicodeEscapesInRawStrings: Boolean = Bits.noUnicodeEscapesInRawStrings.read(bits)

    override def supportsSpaceEscape(inInterpolation: Boolean): Boolean =
      languageLevel >= ScalaLanguageLevel.Scala_3_10 ||
        (!inInterpolation && Bits.hasLtsSpaceEscape.read(bits))

    def `optional braces for method arguments`: Boolean =
      indentationBasedSyntaxEnabled && languageLevel >= ScalaLanguageLevel.Scala_3_3

    def `named tuples`: Boolean =
      languageLevel >= ScalaLanguageLevel.Scala_3_5

    override def `new context bounds and givens`: Boolean =
      languageLevel >= ScalaLanguageLevel.Scala_3_6

    override def `supports 'into' modifier`: Boolean = {
      // stabilized in 3.9, before that it was a preview feature (since 3.7)
      languageLevel >= ScalaLanguageLevel.Scala_3_9 ||
        (hasPreviewFlag && languageLevel >= ScalaLanguageLevel.Scala_3_7)
    }

    def copy(
      version:                        ScalaVersion,
      isSource3:                      Boolean = this.isSource3,
      isSource3UnicodeEscapesRaw:     Boolean = this.isSource3UnicodeEscapesRaw,
      hasNoIndentFlag:                Boolean = this.hasNoIndentFlag,
      hasOldSyntaxFlag:               Boolean = this.hasOldSyntaxFlag,
      hasDeprecationFlag:             Boolean = this.hasDeprecationFlag,
      hasSourceFutureFlag:            Boolean = this.hasSourceFutureFlag,
      hasMetaEnabled:                 Boolean = this.hasMetaEnabled,
      hasUnderscoreWildcardsDisabled: Boolean = this.hasUnderscoreWildcardsDisabled,
      hasPreviewFlag:                 Boolean = this.hasPreviewFlag,
      hasCaptureCheckingEnabled:      Boolean = this.hasCaptureCheckingEnabled
    ): SerializableScalaFeatures =
      ScalaFeatures(
        version = version,
        isSource3 = isSource3,
        isSource3UnicodeEscapesRaw = isSource3UnicodeEscapesRaw,
        hasNoIndentFlag = hasNoIndentFlag,
        hasOldSyntaxFlag = hasOldSyntaxFlag,
        hasDeprecationFlag = hasDeprecationFlag,
        hasSourceFutureFlag = hasSourceFutureFlag,
        hasMetaEnabled = hasMetaEnabled,
        hasUnderscoreWildcardsDisabled = hasUnderscoreWildcardsDisabled,
        hasPreviewFlag = hasPreviewFlag,
        hasCaptureCheckingEnabled = hasCaptureCheckingEnabled,
        hasRelaxedLambdaSyntaxFlag = hasRelaxedLambdaSyntaxFlag,
      )

    def serializeToInt: Int = bits
  }

  final case class PsiContextFeatures(@Nullable psi: PsiElement, delegate: ScalaFeatures) extends ScalaFeatures {
    override val psiContext: Option[PsiElement] = Option(psi)

    override def languageLevel: ScalaLanguageLevel               = delegate.languageLevel
    override def isSource3: Boolean                              = delegate.isSource3
    override def isSource3UnicodeEscapesRaw: Boolean             = delegate.isSource3UnicodeEscapesRaw
    override def hasMetaEnabled: Boolean                         = delegate.hasMetaEnabled
    override def hasTrailingCommasEnabled: Boolean               = delegate.hasTrailingCommasEnabled
    override def hasUnderscoreWildcardsDisabled: Boolean         = delegate.hasUnderscoreWildcardsDisabled
    override def indentationBasedSyntaxEnabled: Boolean          = delegate.indentationBasedSyntaxEnabled
    override def warnAboutDeprecatedInfixCallsEnabled: Boolean   = delegate.warnAboutDeprecatedInfixCallsEnabled
    override def hasPreviewFlag: Boolean                         = delegate.hasPreviewFlag
    override def relaxedLambdaSyntaxEnabled: Boolean             = delegate.relaxedLambdaSyntaxEnabled
    override def `& instead of with`: Boolean                    = delegate.`& instead of with`
    override def `Scala 3 vararg splice syntax`: Boolean         = delegate.`Scala 3 vararg splice syntax`
    override def `Scala 3 wildcard imports`: Boolean             = delegate.`Scala 3 wildcard imports`
    override def `Scala 3 wildcard imports in selector`: Boolean = delegate.`Scala 3 wildcard imports in selector`
    override def `Scala 3 renaming imports`: Boolean             = delegate.`Scala 3 renaming imports`
    override def `soft keywords open and infix`: Boolean         = delegate.`soft keywords open and infix`
    override def `leading infix operator`: Boolean               = delegate.`leading infix operator`
    override def `? as wildcard marker`: Boolean                 = delegate.`? as wildcard marker`
    override def `case in pattern bindings`: Boolean             = delegate.`case in pattern bindings`
    override def usingInArgumentsEnabled: Boolean                = delegate.usingInArgumentsEnabled
    override def noUnicodeEscapesInRawStrings: Boolean           = delegate.noUnicodeEscapesInRawStrings
    override def supportsSpaceEscape(inInterpolation: Boolean): Boolean = delegate.supportsSpaceEscape(inInterpolation)
    override def `optional braces for method arguments`: Boolean = delegate.`optional braces for method arguments`
    override def `named tuples`: Boolean                         = delegate.`named tuples`
    override def `new context bounds and givens`: Boolean        = delegate.`named tuples`
    override def `supports 'into' modifier`: Boolean             = delegate.`supports 'into' modifier`
    override def `parses capture checking`: Boolean            = delegate.`parses capture checking`
  }

  private val minorVersion2  = Version("2")
  private val minorVersion6  = Version("6")
  private val minorVersion9  = Version("9")
  private val minorVersion10 = Version("10")
  private val minorVersion12 = Version("12")
  private val minorVersion14 = Version("14")
  private val minorVersion16 = Version("16")
  private val minorVersion18 = Version("18")

  private val ScalaVersion_2_12_2 = ScalaVersion.Latest.Scala_2_12.withMinor(2)

  def deserializeFromInt(bits: Int): ScalaFeatures = new SerializableScalaFeatures(bits)

  def apply(
    version: ScalaVersion,
    compilerOptions: ScalaCompilerOptions,
    hasMetaEnabled: Boolean,
  ): SerializableScalaFeatures =
    ScalaFeatures(
      version = version,
      isSource3 = compilerOptions.Scala2.source3Options.isSource3Enabled,
      isSource3UnicodeEscapesRaw = compilerOptions.Scala2.source3Options.unicodeEscapesRaw,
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

  def apply(
    version: ScalaVersion,
    isSource3: Boolean,
    isSource3UnicodeEscapesRaw: Boolean,
    hasNoIndentFlag: Boolean,
    hasOldSyntaxFlag: Boolean,
    hasDeprecationFlag: Boolean,
    hasSourceFutureFlag: Boolean,
    hasMetaEnabled: Boolean,
    hasUnderscoreWildcardsDisabled: Boolean,
    hasPreviewFlag: Boolean,
    hasCaptureCheckingEnabled: Boolean,
    hasRelaxedLambdaSyntaxFlag: Boolean = false,
  ): SerializableScalaFeatures = {

    val languageLevel = version.languageLevel
    val isScala3 = languageLevel.isScala3

    val `in >= 2.12.2` =
      version >= ScalaVersion_2_12_2

    val `in >= 2.12.14 or 2.13.6 with -XSource:3 or 3`: Boolean =
      forMinorVersion(version, isScala3, _ >= minorVersion14 && isSource3, _ >= minorVersion6 && isSource3)
    val `in >= 2.12.15 or 2.13.7 with -XSource:3 or 3`: Boolean =
      forMinorVersion(version, isScala3, _ > minorVersion14 && isSource3, _ > minorVersion6 && isSource3)
    val `in >= 2.12.15 or 2.13.7 or 3`: Boolean =
      forMinorVersion(version, isScala3, _ > minorVersion14, _ > minorVersion6)
    val `in >= 2.12.16 or 2.13.9 or 3`: Boolean =
      forMinorVersion(version, isScala3, _ >= minorVersion16, _ >= minorVersion9)

    // http://dotty.epfl.ch/docs/reference/other-new-features/indentation.html
    // Significant indentation is enabled by default.
    // It can be turned off by giving any of the options -no-indent, -old-syntax and -language:Scala2
    // (NOTE: looks like -language:Scala2 doesn't affect anything in the compiler)
    val indentationBasedSyntaxEnabled: Boolean =
      isScala3 && !(hasNoIndentFlag || hasOldSyntaxFlag)

    val warnAboutDeprecatedInfixCallsEnabled: Boolean =
      isScala3 && hasDeprecationFlag && hasSourceFutureFlag

    val usingInArgumentsEnabled = forMinorVersion(version, isScala3, _ >= minorVersion18, _ >= minorVersion12)

    val noUnicodeEscapesInRawStrings = forMinorVersion(version, isScala3, _ => false, _ >= minorVersion14 && isSource3 && isSource3UnicodeEscapesRaw)
    
    val hasLtsSpaceEscape = languageLevel == ScalaLanguageLevel.Scala_3_3 && version.minorVersion >= minorVersion10

    create(
      languageLevel = languageLevel,
      isSource3   = isSource3,
      hasNoIndentFlag = hasNoIndentFlag,
      hasOldSyntaxFlag = hasOldSyntaxFlag,
      hasDeprecationFlag = hasDeprecationFlag,
      hasSourceFutureFlag = hasSourceFutureFlag,
      hasMetaEnabled = hasMetaEnabled,
      hasUnderscoreWildcardsDisabled = hasUnderscoreWildcardsDisabled,
      indentationBasedSyntaxEnabled = indentationBasedSyntaxEnabled,
      warnAboutDeprecatedInfixCallsEnabled = warnAboutDeprecatedInfixCallsEnabled,
      hasPreviewFlag = hasPreviewFlag,
      `in >= 2.12.2` = `in >= 2.12.2`,
      `in >= 2.12.14 or 2.13.6 with -XSource:3 or 3` = `in >= 2.12.14 or 2.13.6 with -XSource:3 or 3`,
      `in >= 2.12.15 or 2.13.7 with -XSource:3 or 3` = `in >= 2.12.15 or 2.13.7 with -XSource:3 or 3`,
      `in >= 2.12.15 or 2.13.7 or 3` = `in >= 2.12.15 or 2.13.7 or 3`,
      `in >= 2.12.16 or 2.13.9 or 3` = `in >= 2.12.16 or 2.13.9 or 3`,
      usingInArgumentsEnabled = usingInArgumentsEnabled,
      noUnicodeEscapesInRawStrings = noUnicodeEscapesInRawStrings,
      hasLtsSpaceEscape = hasLtsSpaceEscape,
      hasCaptureCheckingEnabled = hasCaptureCheckingEnabled,
      hasRelaxedLambdaSyntaxFlag = hasRelaxedLambdaSyntaxFlag,
    )
  }

  val defaultScala2: SerializableScalaFeatures = onlyByVersion(ScalaVersion.Latest.Scala_2_13)
  val defaultScala3: SerializableScalaFeatures = onlyByVersion(ScalaVersion.Latest.Scala_3)
  val default: SerializableScalaFeatures = defaultScala2

  def defaultForLanguage(scalaLanguage: Language): SerializableScalaFeatures =
    if (scalaLanguage == Scala3Language.INSTANCE)
      defaultScala3
    else
      default

  val `-Xsource:3 in 2.12.14 or 2.13.6`: SerializableScalaFeatures = default.copy(
    version = ScalaVersion.Latest.Scala_2_13.withMinor(6),
    isSource3 = true
  )

  val `-Xsource:3 in 2.12.15 or 2.13.7`: SerializableScalaFeatures = `-Xsource:3 in 2.12.14 or 2.13.6`
    .copy(ScalaVersion.Latest.Scala_2_13.withMinor(7))

  /**
   * A proxy for [[onlyByVersion]].
   * The only difference is the return type.
   *
   * [[SerializableScalaFeatures]] is a value class that is visible as [[Int]] from Java/Kotlin.
   * Therefore, a less specific [[ScalaFeatures]] is used as a return type
   */
  def onlyByVersionJvmCompatible(version: ScalaVersion): ScalaFeatures = onlyByVersion(version)

  def onlyByVersion(version: ScalaVersion): SerializableScalaFeatures =
    ScalaFeatures(
      version,
      isSource3 = false,
      isSource3UnicodeEscapesRaw = version.isScala3,
      hasNoIndentFlag = false,
      hasOldSyntaxFlag = false,
      hasDeprecationFlag = false,
      hasSourceFutureFlag = false,
      hasMetaEnabled = false,
      hasUnderscoreWildcardsDisabled = false,
      hasPreviewFlag = false,
      hasCaptureCheckingEnabled = false,
    )

  def custom(
    version:                        ScalaVersion,
    isSource3:                      Boolean = false,
    isSource3UnicodeEscapesRaw:     java.lang.Boolean = null,
    hasNoIndentFlag:                Boolean = false,
    hasOldSyntaxFlag:               Boolean = false,
    hasDeprecationFlag:             Boolean = false,
    hasSourceFutureFlag:            Boolean = false,
    hasMetaEnabled:                 Boolean = false,
    hasUnderscoreWildcardsDisabled: Boolean = false,
    hasPreviewFlag:                 Boolean = false,
    hasCaptureCheckingEnabled:      Boolean = false
  ): SerializableScalaFeatures =
    ScalaFeatures(
      version,
      isSource3 = isSource3,
      isSource3UnicodeEscapesRaw = Option(isSource3UnicodeEscapesRaw).fold(version.isScala3)(identity),
      hasNoIndentFlag = hasNoIndentFlag,
      hasOldSyntaxFlag = hasOldSyntaxFlag,
      hasDeprecationFlag = hasDeprecationFlag,
      hasSourceFutureFlag = hasSourceFutureFlag,
      hasMetaEnabled = hasMetaEnabled,
      hasUnderscoreWildcardsDisabled = hasUnderscoreWildcardsDisabled,
      hasPreviewFlag = hasPreviewFlag,
      hasCaptureCheckingEnabled = hasCaptureCheckingEnabled,
    )

  val CreatedWithScalaFeatures: Key[ScalaFeatures] =
    Key.create[ScalaFeatures]("created.with.scala.features")

  def getAttachedScalaFeatures(file: PsiFile): Option[ScalaFeatures] =
    Option(file.getUserData(CreatedWithScalaFeatures))

  def setAttachedScalaFeatures(file: PsiFile, features: ScalaFeatures): Unit =
    file.putUserData(CreatedWithScalaFeatures, features)

  private def forPsi(psi: PsiElement): Option[ScalaFeatures] = {
    val containingFile = Option(psi.getContainingFile)
    containingFile.map(forFile)
  }

  /**
   * @note It may happen that psi element (and containing psi file),
   *       that is being passed as a context to some `ScalaPsiElementFactory` method is already synthetic.
   *       In this case we just use ScalaFeatures stored in/attached to containing file userdata.
   *       However not all synthetic/non-physical files are created by ScalaPsiElementFactory.
   *       That's why we need to fallback to features extracted from module
   *       Examples:
   *        - temp files, created for intention preview
   *        - in-memory files created in light unit tests
   */
  @inline
  private def forFile(file: PsiFile): ScalaFeatures = {
    val featuresAttached =
      if (!file.isPhysical)
        getAttachedScalaFeatures(file)
      else
        None
    val featuresAttachedOrFromModule = featuresAttached.orElse(file.module.map(_.features))
    val result = featuresAttachedOrFromModule.getOrElse(if (file.isScala3File) defaultScala3 else default)
    result
  }

  implicit def forPsiOrDefault(@Nullable psi: PsiElement): ScalaFeatures = {
    val delegate =
      if (psi eq null) ScalaFeatures.default
      else             forPsi(psi).getOrElse(default)

    PsiContextFeatures(psi, delegate)
  }

  def forParserTests(version: ScalaVersion): ScalaFeatures =
    default.copy(
      version = version,
      hasMetaEnabled = true
    )

  def version: Int = Bits.version

  private def forMinorVersion[T](version: ScalaVersion, default: T, in12: Version => T, in13: Version => T): T =
    version.languageLevel match {
      case ScalaLanguageLevel.Scala_2_12 => in12(version.minorVersion)
      case ScalaLanguageLevel.Scala_2_13 => in13(version.minorVersion)
      case _ => default
    }

  private def create(
    languageLevel:                                  ScalaLanguageLevel,
    isSource3:                                      Boolean,
    hasNoIndentFlag:                                Boolean,
    hasOldSyntaxFlag:                               Boolean,
    hasDeprecationFlag:                             Boolean,
    hasSourceFutureFlag:                            Boolean,
    hasMetaEnabled:                                 Boolean,
    hasUnderscoreWildcardsDisabled:                 Boolean,
    indentationBasedSyntaxEnabled:                  Boolean,
    warnAboutDeprecatedInfixCallsEnabled:           Boolean,
    hasPreviewFlag:                                 Boolean,
    `in >= 2.12.2`:                                 Boolean,
    `in >= 2.12.14 or 2.13.6 with -XSource:3 or 3`: Boolean,
    `in >= 2.12.15 or 2.13.7 with -XSource:3 or 3`: Boolean,
    `in >= 2.12.15 or 2.13.7 or 3`:                 Boolean,
    `in >= 2.12.16 or 2.13.9 or 3`:                 Boolean,
    usingInArgumentsEnabled:                        Boolean,
    noUnicodeEscapesInRawStrings:                   Boolean,
    hasLtsSpaceEscape:                              Boolean,
    hasCaptureCheckingEnabled:                      Boolean,
    hasRelaxedLambdaSyntaxFlag:                     Boolean,
  ): SerializableScalaFeatures = {
    val bits = Ref.create[Int]

    Bits.languageLevel.write(bits, languageLevel)
    Bits.isSource3.write(bits, isSource3)
    Bits.hasNoIndentFlag.write(bits, hasNoIndentFlag)
    Bits.hasOldSyntaxFlag.write(bits, hasOldSyntaxFlag)
    Bits.hasDeprecationFlag.write(bits, hasDeprecationFlag)
    Bits.hasSourceFutureFlag.write(bits, hasSourceFutureFlag)
    Bits.hasMetaEnabled.write(bits, hasMetaEnabled)
    Bits.hasUnderscoreWildcardsDisabled.write(bits, hasUnderscoreWildcardsDisabled)
    Bits.indentationBasedSyntaxEnabled.write(bits, indentationBasedSyntaxEnabled)
    Bits.warnAboutDeprecatedInfixCallsEnabled.write(bits, warnAboutDeprecatedInfixCallsEnabled)
    Bits.previewFlag.write(bits, hasPreviewFlag)
    Bits.`in >= 2.12.2`.write(bits, `in >= 2.12.2`)
    Bits.`in >= 2.12.14 or 2.13.6 with -XSource:3 or 3`.write(bits, `in >= 2.12.14 or 2.13.6 with -XSource:3 or 3`)
    Bits.`in >= 2.12.15 or 2.13.7 with -XSource:3 or 3`.write(bits, `in >= 2.12.15 or 2.13.7 with -XSource:3 or 3`)
    Bits.`in >= 2.12.15 or 2.13.7 or 3`.write(bits, `in >= 2.12.15 or 2.13.7 or 3`)
    Bits.`in >= 2.12.16 or 2.13.9 or 3`.write(bits, `in >= 2.12.16 or 2.13.9 or 3`)
    Bits.usingInArgumentsEnabled.write(bits, usingInArgumentsEnabled)
    Bits.noUnicodeEscapesInRawStrings.write(bits, noUnicodeEscapesInRawStrings)
    Bits.hasLtsSpaceEscape.write(bits, hasLtsSpaceEscape)
    Bits.hasCaptureCheckingEnabled.write(bits, hasCaptureCheckingEnabled)
    Bits.hasRelaxedLambdaSyntaxFlag.write(bits, hasRelaxedLambdaSyntaxFlag)

    new SerializableScalaFeatures(bits.get())
  }

  //noinspection TypeAnnotation
  private object Bits extends BitMaskStorage {
    val languageLevel                        = jEnum[ScalaLanguageLevel]("languageLevel")
    val isSource3                            = bool("isSource3")
    val isSource3UnicodeEscapesRaw           = bool("isSource3UnicodeEscapesRaw")
    val hasNoIndentFlag                      = bool("hasNoIndentFlag")
    val hasOldSyntaxFlag                     = bool("hasOldSyntaxFlag")
    val hasDeprecationFlag                   = bool("hasDeprecationFlag")
    val hasSourceFutureFlag                  = bool("hasSourceFutureFlag")
    val indentationBasedSyntaxEnabled        = bool("indentationBasedSyntaxEnabled")
    val hasMetaEnabled                       = bool("hasMetaEnabled")
    val hasUnderscoreWildcardsDisabled       = bool("hasUnderscoreWildcardsDisabled")
    val warnAboutDeprecatedInfixCallsEnabled = bool("warnAboutDeprecatedInfixCallsEnabled")
    val previewFlag                          = bool("previewFlag")

    val `in >= 2.12.2`                       = bool("in >= 2.12.2")

    val `in >= 2.12.14 or 2.13.6 with -XSource:3 or 3` = bool("in >= 2.12.14 or 2.13.6 with -XSource:3 or 3")
    val `in >= 2.12.15 or 2.13.7 with -XSource:3 or 3` = bool("in >= 2.12.15 or 2.13.7 with -XSource:3 or 3")

    val `in >= 2.12.15 or 2.13.7 or 3` = bool("in >= 2.12.15 or 2.13.7 or 3")
    val `in >= 2.12.16 or 2.13.9 or 3` = bool("in >= 2.12.16 or 2.13.9 or 3")

    val usingInArgumentsEnabled = bool("usingInArgumentsEnabled")
    val noUnicodeEscapesInRawStrings = bool("noUnicodeEscapesInRawStrings")
    val hasCaptureCheckingEnabled = bool("hasCaptureCheckingEnabled")
    val hasRelaxedLambdaSyntaxFlag = bool("hasRelaxedLambdaSyntaxFlag")
    val hasLtsSpaceEscape = bool("hasLtsSpaceEscape")

    override val version: Int = finishAndMakeVersion()
  }
}
