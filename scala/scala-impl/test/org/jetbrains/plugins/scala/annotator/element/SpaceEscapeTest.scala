package org.jetbrains.plugins.scala.annotator.element

import org.jetbrains.plugins.scala.ScalaVersion
import org.jetbrains.plugins.scala.annotator.AnnotatorHolderMock
import org.jetbrains.plugins.scala.base.SimpleTestCase
import org.jetbrains.plugins.scala.extensions.{IteratorExt, PsiElementExt}
import org.jetbrains.plugins.scala.format.{ScStringLiteralParser, Text}
import org.jetbrains.plugins.scala.lang.psi.api.base.literals.{ScCharLiteral, ScStringLiteral}
import org.jetbrains.plugins.scala.project.ScalaFeatures
import org.junit.Assert.{assertEquals, assertNull}

class SpaceEscapeTest extends SimpleTestCase {
  def testScala2(): Unit = checkVersion("2.13.18", literals = false, interpolation = false)
  def testBeforeLtsBackport(): Unit = checkVersion("3.3.9", literals = false, interpolation = false)
  def testLtsBackport(): Unit = checkVersion("3.3.10", literals = true, interpolation = false)
  def testLtsRelease(): Unit = checkVersion("3.3.10", literals = true, interpolation = false)
  def testBeforeMainlineRelease(): Unit = checkVersion("3.9.0", literals = false, interpolation = false)
  def testMainlineRelease(): Unit = checkVersion("3.10.0", literals = true, interpolation = true)

  private def checkVersion(version: String, literals: Boolean, interpolation: Boolean): Unit = {
    val features = ScalaFeatures.onlyByVersion(ScalaVersion.fromString(version).get)
    def parse(source: String) = parseScalaFile(s"object Test { val x = $source }", features)

    def checkString(source: String, expected: Option[String]): Unit = {
      val file = parse(source)
      val literal = file.depthFirst().findByType[ScStringLiteral].get
      val holder = new AnnotatorHolderMock(file)
      ScStringLiteralAnnotator.annotate(literal, typeAware = false)(using holder)
      assertEquals(source, if (expected.isDefined) Nil else List("\\s"), holder.errorAnnotations.map(_.element))

      val escaper = literal.createLiteralTextEscaper
      val range = literal.contentRangeInParent
      val decoded = new java.lang.StringBuilder
      assertEquals(source, expected.isDefined, escaper.decode(range, decoded))
      expected.foreach { value =>
        assertEquals(source, value, literal.getValue)
        assertEquals(source, value, decoded.toString)
        assertEquals(source, Some(Seq(Text(value))), ScStringLiteralParser.parse(literal, checkStripMargin = false))
        // All examples end in 'b', including those where an escape contracts to one character.
        assertEquals(source, range.getEndOffset - 1, escaper.getOffsetInHost(value.length - 1, range))
      }
    }

    checkString("\"a\\sb\"", Option.when(literals)("a b"))
    checkString("s\"a\\sb\"", Option.when(interpolation)("a b"))
    checkString("f\"a\\sb\"", Option.when(interpolation)("a b"))
    checkString("s\"\"\"a\\sb\"\"\"", Option.when(interpolation)("a b"))
    checkString("raw\"a\\sb\"", Some("a\\sb"))
    checkString("\"\"\"a\\sb\"\"\"", Some("a\\sb"))
    checkString("\"a\\\\sb\"", Some("a\\sb"))

    val charFile = parse("'\\s'")
    val char = charFile.depthFirst().findByType[ScCharLiteral].get
    if (literals) assertEquals(Character.valueOf(' '), char.getValue)
    else assertNull(char.getValue)
  }
}
