package org.jetbrains.plugins.scala.project

final class ScalaCompilerOptions(options: Seq[String], languageLevel: ScalaLanguageLevel) {
  val flags: Set[String] = ScalaCompilerOptions.normalize(options).toSet

  val hasDeprecationFlag: Boolean = flags.contains("-deprecation") || flags.contains("--deprecation")

  object Scala2 {
    val source3Options: Source3Options = Source3Options.fromAdditionalCompilerFlags(flags)
    val kindProjectorUnderscorePlaceholdersEnabled: Boolean = flags.contains("-P:kind-projector:underscore-placeholders")
  }

  object Scala3 {
    private val languageFeatures = ScalaCompilerOptions.parseLanguageFeatures(flags)

    val hasSourceFutureFlag: Boolean = flags.contains("-source:future") || flags.contains("--source:future")
    val hasSource3Migration: Boolean = flags.contains("-source:3.0-migration") || flags.contains("--source:3.0-migration")
    val hasNoIndentFlag: Boolean = flags.contains("-no-indent")
    val hasOldSyntaxFlag: Boolean = flags.contains("-old-syntax")
    val hasPreviewFlag: Boolean = flags.contains("-preview")
    val hasRelaxedLambdaSyntaxFlag: Boolean = languageFeatures.contains("experimental.relaxedLambdaSyntax")
    val hasCaptureCheckingEnabled: Boolean = languageFeatures.contains("experimental.captureChecking") || flags.contains("-Yexplicit-nulls")
    val hasStrictEquality: Boolean = languageFeatures.contains("strictEquality")
    val hasNamedTypeArguments: Boolean = languageFeatures.contains("experimental.namedTypeArguments")

    val YKindProjectorOptionEnabled: Boolean =
      languageLevel < ScalaLanguageLevel.Scala_3_5 && flags.exists(_.startsWith("-Ykind-projector"))
    val XKindProjectorOptionEnabled: Boolean =
      languageLevel >= ScalaLanguageLevel.Scala_3_5 && flags.exists(_.startsWith("-Xkind-projector"))
    val YKindProjectorUnderscoresOptionEnabled: Boolean =
      languageLevel < ScalaLanguageLevel.Scala_3_5 && flags.contains("-Ykind-projector:underscores")
    val XKindProjectorUnderscoresOptionEnabled: Boolean =
      languageLevel >= ScalaLanguageLevel.Scala_3_5 && flags.contains("-Xkind-projector:underscores")
  }

  val hasUnderscoreWildcardsDisabled: Boolean =
    Scala2.kindProjectorUnderscorePlaceholdersEnabled ||
      Scala3.YKindProjectorUnderscoresOptionEnabled ||
      Scala3.XKindProjectorUnderscoresOptionEnabled
}

private[scala] object ScalaCompilerOptions {
  private val LanguageOptionRegex = "--?language:(.*)".r

  private def parseLanguageFeatures(flags: Set[String]): Set[String] =
    flags.iterator.collect { case LanguageOptionRegex(features) => features }.flatMap(_.split(',')).toSet

  /** Preserve malformed options here; the compiler (or strict imported-test validation) reports them. */
  def normalize(options: Seq[String]): Seq[String] = {
    val iterator = options.iterator.buffered
    iterator.map {
      case option @ ("-source" | "--source" | "-language" | "--language") if iterator.hasNext && !iterator.head.startsWith("-") =>
        s"$option:${iterator.next()}"
      case option => option
    }.toSeq
  }
}
