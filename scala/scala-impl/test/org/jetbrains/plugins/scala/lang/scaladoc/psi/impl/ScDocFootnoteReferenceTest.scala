package org.jetbrains.plugins.scala.lang.scaladoc.psi.impl

import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.psi.PsiReference
import com.intellij.psi.impl.source.resolve.reference.impl.PsiMultiReference
import org.jetbrains.plugins.scala.base.ScalaLightCodeInsightFixtureTestCase
import org.jetbrains.plugins.scala.util.runners.{MultipleScalaVersionsJUnit4Runner, RunWithScalaVersions, TestScalaVersion}
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** The references of footnotes in the text of a Markdown comment (SCL-26683). */
abstract class ScDocFootnoteReferenceTestBase extends ScalaLightCodeInsightFixtureTestCase {
  private val Caret = "<caret>"

  /** The label of the footnote reference at the caret, and the text from the offset that it resolves to. */
  protected def footnoteAtCaret(text: String): Option[(String, String)] = {
    myFixture.configureByText("Foo.scala", text)
    val file = myFixture.getFile

    val references: Seq[PsiReference] = file.findReferenceAt(myFixture.getCaretOffset) match {
      case null                  => Seq.empty
      case multi: PsiMultiReference => multi.getReferences.toSeq
      case reference             => Seq(reference)
    }
    references.collectFirst { case footnote: ScDocFootnoteReference =>
      val target = footnote.resolve()
      (footnote.getCanonicalText, file.getText.substring(target.getTextRange.getStartOffset).takeWhile(_ != '\n'))
    }
  }

  protected final val ReferenceAndDefinition =
    s"""/** A statement[^no${Caret}te].
       |  *
       |  * [^note]: Supporting explanation.
       |  */
       |class Foo
       |""".stripMargin
}

@RunWith(classOf[MultipleScalaVersionsJUnit4Runner])
@RunWithScalaVersions(Array(
  TestScalaVersion.Scala_3_3_10_RC1,
  TestScalaVersion.Scala_3_9_1_RC1,
  TestScalaVersion.Scala_3_10_1_RC1,
  TestScalaVersion.Scala_3_10,
))
class ScDocFootnoteReferenceTest extends ScDocFootnoteReferenceTestBase {
  @Test
  def testGoToDefinition(): Unit = {
    myFixture.configureByText("Foo.scala", ReferenceAndDefinition)
    myFixture.performEditorAction(IdeActions.ACTION_GOTO_DECLARATION)
    myFixture.checkResult(
      """/** A statement[^note].
        |  *
        |  * <caret>[^note]: Supporting explanation.
        |  */
        |class Foo
        |""".stripMargin
    )
  }

  @Test
  def testReferenceAndDefinition(): Unit =
    assertEquals(Some(("note", "[^note]: Supporting explanation.")), footnoteAtCaret(ReferenceAndDefinition))

  @Test
  def testFirstOfDuplicateDefinitions(): Unit = assertEquals(
    Some(("d", "[^d]: first definition.")),
    footnoteAtCaret(
      """/** Duplicate[^<caret>d].
        |  *
        |  * [^d]: first definition.
        |  * [^d]: second definition.
        |  */
        |class Foo
        |""".stripMargin
    )
  )

  // The mapping of the offsets has to consider the lines that the code block is split into
  @Test
  def testAfterCodeBlock(): Unit = assertEquals(
    Some(("n", "[^n]: Note after {{{ code }}}.")),
    footnoteAtCaret(
      """/** Code {{{ val x = 1 }}} and a reference[^<caret>n].
        |  *
        |  * > quote
        |  *
        |  * [^n]: Note after {{{ code }}}.
        |  */
        |class Foo
        |""".stripMargin
    )
  )

  @Test
  def testDefinitionInTag(): Unit = assertEquals(
    Some(("p", "[^p]: Note of the parameter.")),
    footnoteAtCaret(
      """/** Description[^d].
        |  *
        |  * [^d]: Note of the description.
        |  *
        |  * @param x the x[^<caret>p]
        |  *
        |  *          [^p]: Note of the parameter.
        |  */
        |class Foo(x: Int)
        |""".stripMargin
    )
  )

  // The description and every tag have their own notes
  @Test
  def testDefinitionOfOtherPart(): Unit = assertEquals(
    None,
    footnoteAtCaret(
      """/** Description.
        |  *
        |  * [^d]: Note of the description.
        |  *
        |  * @param x the x[^<caret>d]
        |  */
        |class Foo(x: Int)
        |""".stripMargin
    )
  )

  @Test
  def testWithoutDefinition(): Unit = assertEquals(
    None,
    footnoteAtCaret(
      """/** Missing[^mis<caret>sing] and defined[^a].
        |  *
        |  * [^a]: Note A.
        |  */
        |class Foo
        |""".stripMargin
    )
  )

  @Test
  def testInCode(): Unit = assertEquals(
    None,
    footnoteAtCaret(
      """/** In code `[^<caret>a]` and defined[^a].
        |  *
        |  * [^a]: Note A.
        |  */
        |class Foo
        |""".stripMargin
    )
  )

  @Test
  def testOutsideOfLabel(): Unit = assertEquals(
    None,
    footnoteAtCaret(
      """/** A state<caret>ment[^note].
        |  *
        |  * [^note]: Supporting explanation.
        |  */
        |class Foo
        |""".stripMargin
    )
  )
}

@RunWith(classOf[MultipleScalaVersionsJUnit4Runner])
@RunWithScalaVersions(Array(
  TestScalaVersion.Scala_3_3_0,
  TestScalaVersion.Scala_3_8,
))
class ScDocFootnoteReferenceEarlierScaladocTest extends ScDocFootnoteReferenceTestBase {
  @Test
  def testReferenceAndDefinition(): Unit = assertEquals(None, footnoteAtCaret(ReferenceAndDefinition))
}
