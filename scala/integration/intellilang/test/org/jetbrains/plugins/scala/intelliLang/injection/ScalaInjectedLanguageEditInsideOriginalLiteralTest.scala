package org.jetbrains.plugins.scala.intelliLang.injection

import com.intellij.testFramework.EditorTestUtil
import org.jetbrains.plugins.scala.ScalaVersion
import org.jetbrains.plugins.scala.base.EditorActionTestBase
import org.junit.Assert.{assertEquals, assertTrue}

import scala.compiletime.uninitialized

/**
 * Tests for editing code inside a string literal with an injected file
 */
class ScalaInjectedLanguageEditInsideOriginalLiteralTest extends EditorActionTestBase {

  import EditorTestUtil.CARET_TAG as Caret
  import org.jetbrains.plugins.scala.util.MultilineStringUtil.MultilineQuotes as Quotes

  private var scalaInjectionTestFixture: ScalaInjectionTestFixture = uninitialized

  override protected def supportedIn(version: ScalaVersion): Boolean =
    version >= ScalaVersion.Latest.Scala_2_13

  override protected def setUp(): Unit = {
    super.setUp()

    scalaInjectionTestFixture = new ScalaInjectionTestFixture(getProject, getFixture)
  }

  private def doEnterTestInInjection(before: String, after: String): Unit = {
    performTest(before, after) { () =>
      scalaInjectionTestFixture.assertHasSomeInjectedLanguageAtCaret()
      performEnterAction()
    }
  }

  private def doTypingTestInInjection(
    textToType: String,
    before: String,
    after: String,
    fileName: String = defaultFileName,
  ): Unit = {
    performTest(before, after, fileName) { () =>
      scalaInjectionTestFixture.assertHasSomeInjectedLanguageAtCaret()
      performTypingAction(textToType)
    }
  }

  private def doTypingTestInPhysicalFile(textToType: String, before: String, after: String, fileName: String): Unit = {
    val caretOffset = before.indexOf(CARET)
    assertTrue(s"$CARET tag is expected in test data", caretOffset >= 0)

    val file = getFixture.addFileToProject(fileName, before.replace(CARET, ""))
    getFixture.openFileInEditor(file.getVirtualFile)
    getEditor.getCaretModel.moveToOffset(caretOffset)

    scalaInjectionTestFixture.assertHasSomeInjectedLanguageAtCaret()
    performTypingAction(textToType)

    assertEquals(after.replace(CARET, ""), getEditor.getDocument.getText)
    assertEquals(after.indexOf(CARET), getEditor.getCaretModel.getOffset)
  }

  def testInsertMarginCharOnEnterInsideInjectedFileInMultilineString(): Unit = {
    val before =
      s"""val x =
         |  //language=JSON
         |  $Quotes{
         |    |  "a" : 42,$Caret
         |    |  "b" : 23
         |    |}$Quotes.stripMargin
         |""".stripMargin

    val after =
      s"""val x =
         |  //language=JSON
         |  $Quotes{
         |    |  "a" : 42,
         |    |  $Caret
         |    |  "b" : 23
         |    |}$Quotes.stripMargin
         |""".stripMargin

    doEnterTestInInjection(before, after)
  }

  def testInsertMarginCharOnEnterInsideInjectedFileInMultilineStringWithNonDefaultMargin(): Unit = {
    val before =
      s"""val x =
         |  //language=JSON
         |  $Quotes{
         |    #  "a" : 42,$Caret
         |    #  "b" : 23
         |    #}$Quotes.stripMargin('#')
         |""".stripMargin

    val after =
      s"""val x =
         |  //language=JSON
         |  $Quotes{
         |    #  "a" : 42,
         |    #  $Caret
         |    #  "b" : 23
         |    #}$Quotes.stripMargin('#')
         |""".stripMargin

    doEnterTestInInjection(before, after)
  }

  def testInsertMarginCharOnEnterInsideInjectedFileInMultilineInterpolatedString(): Unit = {
    val before =
      s"""val x =
         |  //language=JSON
         |  s$Quotes{
         |     |  "a" : 42,$Caret
         |     |  "b" : 23
         |     |}$Quotes.stripMargin
         |""".stripMargin

    val after =
      s"""val x =
         |  //language=JSON
         |  s$Quotes{
         |     |  "a" : 42,
         |     |  $Caret
         |     |  "b" : 23
         |     |}$Quotes.stripMargin
         |""".stripMargin

    doEnterTestInInjection(before, after)
  }

  def testInsertMarginCharOnEnterInsideInjectedFileInMultilineInterpolatedStringWithNonDefaultMargin(): Unit = {
    val before =
      s"""val x =
         |  //language=JSON
         |  s$Quotes{
         |     #  "a" : 42,$Caret
         |     #  "b" : 23
         |     #}$Quotes.stripMargin('#')
         |""".stripMargin

    val after =
      s"""val x =
         |  //language=JSON
         |  s$Quotes{
         |     #  "a" : 42,
         |     #  $Caret
         |     #  "b" : 23
         |     #}$Quotes.stripMargin('#')
         |""".stripMargin

    doEnterTestInInjection(before, after)
  }

  // SCL-26063
  def testTypingInScalaInjectionInJavaTextBlock(): Unit = {
    val before =
      s"""public class ScalaInjection {
         |  static void test() {
         |    //language=Scala
         |    String code =
         |        $Quotes{
         |        int i = $CARET
         |        }$Quotes;
         |  }
         |}
         |""".stripMargin

    val after =
      s"""public class ScalaInjection {
         |  static void test() {
         |    //language=Scala
         |    String code =
         |        $Quotes{
         |        int i = 0$CARET
         |        }$Quotes;
         |  }
         |}
         |""".stripMargin

    doTypingTestInPhysicalFile("0", before, after, "ScalaInjection.java")
  }

  def testTypingInScalaInjectionInScalaMultilineString(): Unit = {
    val before =
      s"""object ScalaInjection {
         |  //language=Scala
         |  val code =
         |    $Quotes{
         |    int i = $CARET
         |    }$Quotes
         |}
         |""".stripMargin

    val after =
      s"""object ScalaInjection {
         |  //language=Scala
         |  val code =
         |    $Quotes{
         |    int i = 0$CARET
         |    }$Quotes
         |}
         |""".stripMargin

    doTypingTestInPhysicalFile("0", before, after, "ScalaInjection.scala")
  }

  def testTypingInScalaInjectionInJavaString(): Unit = {
    val before =
      s"""public class ScalaInjection {
         |  static void test() {
         |    //language=Scala
         |    String code = "int i = $CARET";
         |  }
         |}
         |""".stripMargin

    val after =
      s"""public class ScalaInjection {
         |  static void test() {
         |    //language=Scala
         |    String code = "int i = 0$CARET";
         |  }
         |}
         |""".stripMargin

    doTypingTestInPhysicalFile("0", before, after, "ScalaInjection.java")
  }

  def testTypingInValidScalaInjectionInJavaTextBlock(): Unit = {
    val before =
      s"""public class ScalaInjection {
         |  static void test() {
         |    //language=Scala
         |    String code =
         |        $Quotes{
         |        val i = $CARET
         |        }$Quotes;
         |  }
         |}
         |""".stripMargin

    val after =
      s"""public class ScalaInjection {
         |  static void test() {
         |    //language=Scala
         |    String code =
         |        $Quotes{
         |        val i = 0$CARET
         |        }$Quotes;
         |  }
         |}
         |""".stripMargin

    doTypingTestInPhysicalFile("0", before, after, "ScalaInjection.java")
  }

  //SCL-22507
  def testTypeColonAfterInvalidJsonProperty_CommentInjection_Multiline(): Unit = {
    doTypingTestInInjection(
      ":",
      s"""object Example {
         |  //language=JSON
         |  \"\"\"{"a":"aaa", b$CARET  }\"\"\"
         |}
         |""".stripMargin,
      s"""object Example {
         |  //language=JSON
         |  \"\"\"{"a":"aaa", "b": $CARET  }\"\"\"
         |}
         |""".stripMargin
    )
  }

  //SCL-22507
  def testTypeColonAfterInvalidJsonProperty_InterpolatorInjection_Multiline(): Unit = {
    doTypingTestInInjection(
      ":",
      s"""object Example {
         |  //1. Via interpolator
         |  implicit class JsonHelper(val sc: StringContext) extends AnyVal {
         |    def json(args: Any*): String = ???
         |  }
         |  json\"\"\"{"a":"aaa", b$CARET }\"\"\"
         |}
         |""".stripMargin,
      s"""object Example {
         |  //1. Via interpolator
         |  implicit class JsonHelper(val sc: StringContext) extends AnyVal {
         |    def json(args: Any*): String = ???
         |  }
         |  json\"\"\"{"a":"aaa", "b": $CARET }\"\"\"
         |}
         |""".stripMargin
    )
  }

  //SCL-22507
  def testTypeColonAfterInvalidJsonProperty_CommentInjection_OneLine(): Unit = {
    //TODO: ignore IJPL-149605 is fixed (we might need to review our implementation as well)
    return
    doTypingTestInInjection(
      ":",
      s"""object Example {
         |  //language=JSON
         |  "{\\"a\\":\\"aaa\\", b$CARET }"
         |}
         |""".stripMargin,
      s"""object Example {
         |  //language=JSON
         |  "{\\"a\\":\\"aaa\\", \\"b\\": $CARET }"
         |}
         |""".stripMargin
    )
  }

  //SCL-22507
  def testTypeColonAfterInvalidJsonProperty_InterpolatorInjection_OneLine(): Unit = {
    //TODO: patch expected data once IJPL-149605 is fixed
    // JSON quotes the property name, but ScInterpolatedStringLiteralImpl.updateText cannot apply the unescaped quotes.
    // Since IJPL-254708, the platform then re-injects the unchanged host, so the space after the colon is not added either.
    doTypingTestInInjection(
      ":",
      s"""object Example {
         |  //1. Via interpolator
         |  implicit class JsonHelper(val sc: StringContext) extends AnyVal {
         |    def json(args: Any*): String = ???
         |  }
         |  json"{\\"a\\":\\"aaa\\", b$CARET }"
         |}
         |""".stripMargin,
      s"""object Example {
         |  //1. Via interpolator
         |  implicit class JsonHelper(val sc: StringContext) extends AnyVal {
         |    def json(args: Any*): String = ???
         |  }
         |  json"{\\"a\\":\\"aaa\\", b:$CARET }"
         |}
         |""".stripMargin
    )
  }
}
