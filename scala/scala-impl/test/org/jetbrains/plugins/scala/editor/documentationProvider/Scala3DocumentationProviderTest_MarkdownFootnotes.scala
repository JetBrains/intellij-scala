package org.jetbrains.plugins.scala.editor.documentationProvider

import org.jetbrains.plugins.scala.editor.documentationProvider.util.ScalaDocumentationsBodySectionTesting
import org.jetbrains.plugins.scala.util.runners.{MultipleScalaVersionsJUnit4Runner, RunWithScalaVersions, TestScalaVersion}
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Markdown footnotes (SCL-26683), which Scaladoc renders since 3.3.10, 3.9.1 and 3.10.1.
 * The expectations follow the pages that Scaladoc 3.10.1 and 3.9.0 generate for the same comments.
 *
 * @see [[https://github.com/scala/scala3/pull/26878]]
 */
abstract class Scala3DocumentationProviderTest_MarkdownFootnotesBase
  extends ScalaDocumentationProviderTestBase
    with ScalaDocumentationsBodySectionTesting {

  protected def doTest(comment: String, expectedBody: String): Unit =
    doGenerateRenderedDocBodyTest(
      s"""$comment
         |class ${|}Foo
         |""".stripMargin,
      expectedBody,
      HtmlSpacesComparisonMode.DontIgnore,
    )

  protected final val ReferenceAndDefinition =
    """/** A statement[^note].
      |  *
      |  * [^note]: Supporting explanation.
      |  */""".stripMargin
}

@RunWith(classOf[MultipleScalaVersionsJUnit4Runner])
@RunWithScalaVersions(Array(
  TestScalaVersion.Scala_3_3_10_RC1,
  TestScalaVersion.Scala_3_9_1_RC1,
  TestScalaVersion.Scala_3_10_1_RC1,
  TestScalaVersion.Scala_3_10,
))
class Scala3DocumentationProviderTest_MarkdownFootnotes extends Scala3DocumentationProviderTest_MarkdownFootnotesBase {
  @Test
  def testReferenceAndDefinition(): Unit = doTest(
    ReferenceAndDefinition,
    """<div class='content'><p>A statement<sup id="fnref-1"><a href="#fn-1">1</a></sup>.</p><div class="footnotes"><hr><ol><li id="fn-1">Supporting explanation. <a href="#fnref-1">&#8617;</a></li></ol></div></div>"""
  )

  // The notes are numbered in the order of their last references
  @Test
  def testRepeatedReferences(): Unit = doTest(
    """/** First[^a][^b], again[^a] and later[^b], finally[^a].
      |  *
      |  * [^a]: Note A.
      |  * [^b]: Note B.
      |  */""".stripMargin,
    """<div class='content'><p>First<sup id="fnref-2"><a href="#fn-2">2</a></sup><sup>,</sup><sup id="fnref-1"><a href="#fn-1">1</a></sup>, again<sup id="fnref-2-1"><a href="#fn-2">2</a></sup> and later<sup id="fnref-1-1"><a href="#fn-1">1</a></sup>, finally<sup id="fnref-2-2"><a href="#fn-2">2</a></sup>.</p><div class="footnotes"><hr><ol><li id="fn-1">Note B. <a href="#fnref-1">&#8617;</a> <a href="#fnref-1-1">&#8617;</a></li><li id="fn-2">Note A. <a href="#fnref-2">&#8617;</a> <a href="#fnref-2-1">&#8617;</a> <a href="#fnref-2-2">&#8617;</a></li></ol></div></div>"""
  )

  @Test
  def testReferencesWithoutDefinition(): Unit = doTest(
    """/** Missing[^missing], other case[^A], in code `[^a]`, escaped \[^a], empty[^] and defined[^a].
      |  *
      |  * [^a]: Note A.
      |  */""".stripMargin,
    """<div class='content'><p>Missing[^missing], other case[^A], in code <code>[^a]</code>, escaped [^a], empty[^] and defined<sup id="fnref-1"><a href="#fn-1">1</a></sup>.</p><div class="footnotes"><hr><ol><li id="fn-1">Note A. <a href="#fnref-1">&#8617;</a></li></ol></div></div>"""
  )

  @Test
  def testDefinitionsWithoutReference(): Unit = doTest(
    """/** Only definitions.
      |  *
      |  * [^unused]: Never referenced.
      |  */""".stripMargin,
    """<div class='content'><p>Only definitions.</p></div>"""
  )

  @Test
  def testDuplicateDefinitions(): Unit = doTest(
    """/** Duplicate[^d] and label with a space[^my note].
      |  *
      |  * [^d]: first definition.
      |  * [^d]: second definition.
      |  * [^my note]: label with a space.
      |  */""".stripMargin,
    """<div class='content'><p>Duplicate<sup id="fnref-1"><a href="#fn-1">1</a></sup> and label with a space<sup id="fnref-2"><a href="#fn-2">2</a></sup>.</p><div class="footnotes"><hr><ol><li id="fn-1">first definition. <a href="#fnref-1">&#8617;</a></li><li id="fn-2">label with a space. <a href="#fnref-2">&#8617;</a></li></ol></div></div>"""
  )

  // A definition ends a paragraph, and is continued by the lines of its own paragraph only
  @Test
  def testEndOfDefinition(): Unit = doTest(
    """/** Paragraph[^p], empty[^e], list[^l] and heading[^h].
      |  * [^p]: right after a line of a paragraph
      |  *     and continued.
      |  *
      |  * [^e]:
      |  * text on the next line.
      |  *
      |  * [^l]: before a list
      |  * - item
      |  *
      |  * [^h]: before a heading
      |  * # Heading
      |  */""".stripMargin,
    """<div class='content'><p>Paragraph<sup id="fnref-1"><a href="#fn-1">1</a></sup>, empty<sup id="fnref-2"><a href="#fn-2">2</a></sup>, list<sup id="fnref-3"><a href="#fn-3">3</a></sup> and heading<sup id="fnref-4"><a href="#fn-4">4</a></sup>.</p><p>text on the next line.</p><ul><li>item</li></ul><h1>Heading</h1><div class="footnotes"><hr><ol><li id="fn-1">right after a line of a paragraph
      |   and continued. <a href="#fnref-1">&#8617;</a></li><li id="fn-2"><a href="#fnref-2">&#8617;</a></li><li id="fn-3">before a list <a href="#fnref-3">&#8617;</a></li><li id="fn-4">before a heading <a href="#fnref-4">&#8617;</a></li></ol></div></div>""".stripMargin
  )

  @Test
  def testReferencesInOtherElements(): Unit = doTest(
    """/** Nested *emphasis[^a]* and **bold[^b]**.
      |  *
      |  * # Title[^a]
      |  *
      |  * - item[^b]
      |  *
      |  * [^a]: A refers to[^b] and itself[^a].
      |  * [^b]: B with a [link](https://example.org) and [[scala.Option]].
      |  */""".stripMargin,
    """<div class='content'><p>Nested <em>emphasis<sup id="fnref-2"><a href="#fn-2">2</a></sup></em> and <strong>bold<sup id="fnref-1"><a href="#fn-1">1</a></sup></strong>.</p><h1>Title<sup id="fnref-2-1"><a href="#fn-2">2</a></sup></h1><ul><li>item<sup id="fnref-1-1"><a href="#fn-1">1</a></sup></li></ul><div class="footnotes"><hr><ol><li id="fn-1">B with a <a href="https://example.org">link</a> and <a href="psi_element://scala.Option"><code>scala.Option</code></a>. <a href="#fnref-1">&#8617;</a> <a href="#fnref-1-1">&#8617;</a> <a href="#fnref-1-2">&#8617;</a></li><li id="fn-2">A refers to<sup id="fnref-1-2"><a href="#fn-1">1</a></sup> and itself<sup id="fnref-2-2"><a href="#fn-2">2</a></sup>. <a href="#fnref-2">&#8617;</a> <a href="#fnref-2-1">&#8617;</a> <a href="#fnref-2-2">&#8617;</a></li></ol></div></div>"""
  )

  @Test
  def testDefinitionInQuoteAndCode(): Unit = doTest(
    """/** In a quote[^q] and in code[^code].
      |  *
      |  * > [^q]: quoted note
      |  *
      |  * ```
      |  * [^code]: not a definition[^q]
      |  * ```
      |  */""".stripMargin,
    """<div class='content'><p>In a quote<sup id="fnref-1"><a href="#fn-1">1</a></sup> and in code[^code].</p><blockquote></blockquote><pre><code>
      |[^code]: not a definition[^q]</code></pre><div class="footnotes"><hr><ol><li id="fn-1">quoted note <a href="#fnref-1">&#8617;</a></li></ol></div></div>""".stripMargin
  )

  // "[^a](url)" is a link, and so is "[text][^a]", even though it does not resolve
  @Test
  def testLinks(): Unit = doTest(
    """/** Inline[^a](https://example.org), reference[text][^a], spaced[^a] [^b] and colon[^a]: text.
      |  *
      |  * [^a]: A.
      |  * [^b]: B.
      |  */""".stripMargin,
    """<div class='content'><p>Inline<a href="https://example.org">^a</a>, reference[text][^a], spaced<sup id="fnref-2"><a href="#fn-2">2</a></sup> <sup id="fnref-1"><a href="#fn-1">1</a></sup> and colon<sup id="fnref-2-1"><a href="#fn-2">2</a></sup>: text.</p><div class="footnotes"><hr><ol><li id="fn-1">B. <a href="#fnref-1">&#8617;</a></li><li id="fn-2">A. <a href="#fnref-2">&#8617;</a> <a href="#fnref-2-1">&#8617;</a></li></ol></div></div>"""
  )

  // The description and every tag have their own notes
  @Test
  def testTags(): Unit = doTest(
    """/** Description[^d].
      |  *
      |  * [^d]: Note of the description.
      |  *
      |  * @param x the x[^p] and the description[^d]
      |  *
      |  *          [^p]: Note of the parameter.
      |  * @return the result[^p]
      |  */""".stripMargin,
    """<div class='content'><p>Description<sup id="fnref-1"><a href="#fn-1">1</a></sup>.</p><div class="footnotes"><hr><ol><li id="fn-1">Note of the description. <a href="#fnref-1">&#8617;</a></li></ol></div></div><table class='sections'><tr><td valign='top' class='section'><p>Params:</td><td valign='top'><code>x</code> &ndash; <span><span></span><span></span>the x<sup id="tag1-fnref-1"><a href="#tag1-fn-1">1</a></sup> and the description[^d]</span><div class="footnotes"><hr><ol><li id="tag1-fn-1">Note of the parameter. <a href="#tag1-fnref-1">&#8617;</a></li></ol></div></td><tr><td valign='top' class='section'><p>Returns:</td><td valign='top'><span><span></span>the result[^p]</span></td></table>"""
  )
}

@RunWith(classOf[MultipleScalaVersionsJUnit4Runner])
@RunWithScalaVersions(Array(
  TestScalaVersion.Scala_3_3_0,
  TestScalaVersion.Scala_3_8,
))
class Scala3DocumentationProviderTest_MarkdownFootnotesEarlierScaladoc extends Scala3DocumentationProviderTest_MarkdownFootnotesBase {
  @Test
  def testReferenceAndDefinition(): Unit = doTest(
    ReferenceAndDefinition,
    """<div class='content'><p>A statement[^note].</p><p>[^note]: Supporting explanation.</p></div>"""
  )

  // A definition with one word is the definition of a link reference
  @Test
  def testDefinitionWithOneWord(): Unit = doTest(
    """/** One word[^w].
      |  *
      |  * [^w]: word
      |  */""".stripMargin,
    """<div class='content'><p>One word<a href="word">^w</a>.</p></div>"""
  )

  @Test
  def testTags(): Unit = doTest(
    """/** Description.
      |  *
      |  * @param x the x[^p]
      |  *
      |  *          [^p]: Note of the parameter.
      |  */""".stripMargin,
    """<div class='content'><p>Description.</p></div><table class='sections'><tr><td valign='top' class='section'><p>Params:</td><td valign='top'><code>x</code> &ndash; <span><span></span><span></span>the x[^p]<p>[^p]: Note of the parameter.</p></span></td></table>"""
  )
}
