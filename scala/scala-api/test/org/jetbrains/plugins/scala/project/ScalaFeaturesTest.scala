package org.jetbrains.plugins.scala.project

import org.jetbrains.plugins.scala.ScalaVersion
import org.junit.jupiter.api.Assertions.{assertEquals, assertFalse, assertSame, assertTrue}
import org.junit.jupiter.api.Test

class ScalaFeaturesTest {
  private val scala3 = ScalaVersion.Latest.Scala_3_3

  @Test
  def parsingFeaturesSurviveSerialization(): Unit = {
    val features = ScalaFeatures.custom(scala3, hasNoIndentFlag = true, hasMetaEnabled = true, hasCaptureCheckingEnabled = true)
    val restored = SerializableScalaParsingFeatures.deserializeFromInt(features.onlyParsingFeatures.serializeToInt)

    assertEquals(features.onlyParsingFeatures, restored)
    assertEquals(scala3.languageLevel, restored.languageLevel)
    assertFalse(restored.indentationBasedSyntaxEnabled)
    assertTrue(restored.hasMetaEnabled)
    assertTrue(restored.`parses capture checking`)
  }

  @Test
  def featuresThatAreNotNeededForParsing(): Unit = {
    val plain = ScalaFeatures.onlyByVersion(scala3)
    assertFalse(plain.warnAboutDeprecatedInfixCallsEnabled)
    assertFalse(plain.`Scala 3 Irrefutable Patterns`)

    val future = ScalaFeatures.custom(scala3, hasDeprecationFlag = true, hasSourceFutureFlag = true)
    assertTrue(future.warnAboutDeprecatedInfixCallsEnabled)
    assertTrue(future.`Scala 3 Irrefutable Patterns`)
    // These compiler options don't change how a file is parsed.
    assertEquals(plain.onlyParsingFeatures, future.onlyParsingFeatures)

    assertTrue(ScalaFeatures.onlyByVersion(ScalaVersion.Latest.Scala_3_4).`Scala 3 Irrefutable Patterns`)
  }

  @Test
  def ofParsingFeatures(): Unit = {
    val all = ScalaFeatures.custom(scala3, hasDeprecationFlag = true, hasSourceFutureFlag = true)
    assertSame(all, ScalaFeatures.ofParsingFeatures(all))
    assertEquals(ScalaFeatures.onlyByVersion(scala3), ScalaFeatures.ofParsingFeatures(all.onlyParsingFeatures))

    val source3 = ScalaFeatures.custom(ScalaVersion.Latest.Scala_2_13.withMinor(14), source3Options = Source3Options.all)
    val restored = ScalaFeatures.ofParsingFeatures(source3.onlyParsingFeatures)
    assertTrue(restored.isSource3)
    assertTrue(restored.source3Options.isSource3Enabled)
    assertTrue(restored.noUnicodeEscapesInRawStrings)
  }
}
