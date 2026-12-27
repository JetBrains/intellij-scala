package org.jetbrains.plugins.scala.lang.psi.impl.factory

import junit.framework.TestCase.{assertEquals, assertTrue}
import org.jetbrains.plugins.scala.base.ScalaLightCodeInsightFixtureTestCase
import org.jetbrains.plugins.scala.extensions.StringExt
import org.jetbrains.plugins.scala.lang.psi.api.toplevel.typedef.{ScClass, ScObject, ScTemplateDefinition, ScTrait}
import org.jetbrains.plugins.scala.lang.psi.impl.ScalaPsiFactory
import org.jetbrains.plugins.scala.lang.psi.impl.ScalaPsiFactory.TemplateDefKind
import org.jetbrains.plugins.scala.{LatestScalaVersions, ScalaVersion}

import scala.reflect.{ClassTag, classTag}

abstract class TemplateDefinitionBuilderTestBase extends ScalaLightCodeInsightFixtureTestCase {

  override protected def setUp(): Unit = {
    super.setUp()
    myFixture.configureByText("test.scala", "")
  }

  protected def doTest[T <: ScTemplateDefinition : ClassTag](definition: ScTemplateDefinition,
                                                             expectedText: String): Unit = {
    val expectedClass = classTag[T].runtimeClass
    val actualClass = definition.getClass
    assertTrue(s"Expected class ${expectedClass.getCanonicalName} is not assignable from created definition's class ${actualClass.getCanonicalName}",
      expectedClass.isAssignableFrom(actualClass))
    assertEquals(expectedText.withNormalizedSeparator, definition.getText.withNormalizedSeparator)
  }

  def testClass(): Unit = doTest[ScClass](
    ScalaPsiFactory.detached(using getProject).createTemplateDefinition(kind = TemplateDefKind.Class),
    "class td"
  )

  def testClassName(): Unit = doTest[ScClass](
    ScalaPsiFactory.detached(using getProject).createTemplateDefinition(kind = TemplateDefKind.Class, name = "MyClass"),
    "class MyClass"
  )

  def testClassWithBlockDefaultFeatures(): Unit = doTest[ScClass](
    ScalaPsiFactory.detached(using getProject).createTemplateDefinition(kind = TemplateDefKind.Class, needsBlock = true),
    "class td {}"
  )

  def testTrait(): Unit = doTest[ScTrait](
    ScalaPsiFactory.detached(using getProject).createTemplateDefinition(kind = TemplateDefKind.Trait),
    "trait td"
  )

  def testObject(): Unit = doTest[ScObject](
    ScalaPsiFactory.detached(using getProject).createTemplateDefinition(kind = TemplateDefKind.Object),
    "object td"
  )
}

class TemplateDefinitionBuilderTest extends TemplateDefinitionBuilderTestBase {
  def testClassWithBlockGivenContext(): Unit = doTest[ScClass](
    ScalaPsiFactory.inFileContext(getFile).createTemplateDefinition(kind = TemplateDefKind.Class, needsBlock = true),
    "class td {}"
  )

  def testClassBody(): Unit = doTest[ScClass](
    ScalaPsiFactory.detached(using getProject).createTemplateDefinition(kind = TemplateDefKind.Class, body = "val field: Int = 2"),
    "class td {val field: Int = 2}"
  )

  def testClassBody2(): Unit = doTest[ScClass](
    ScalaPsiFactory.detached(using getProject).createTemplateDefinition(kind = TemplateDefKind.Class, body = "\nval field: Int = 2\n"),
    """class td {
      |val field: Int = 2
      |}""".stripMargin
  )
}

class TemplateDefinitionBuilderTest_Scala3 extends TemplateDefinitionBuilderTestBase {
  override protected def supportedIn(version: ScalaVersion): Boolean =
    version >= LatestScalaVersions.Scala_3

  override protected def setUp(): Unit = {
    super.setUp()
    getScalaCodeStyleSettings.USE_SCALA3_INDENTATION_BASED_SYNTAX = true
  }

  def testClassWithBlockGivenContext(): Unit = doTest[ScClass](
    ScalaPsiFactory.inFileContext(getFile).createTemplateDefinition(kind = TemplateDefKind.Class, needsBlock = true),
    """class td:
      |end td""".stripMargin
  )

  def testClassBody(): Unit = doTest[ScClass](
    ScalaPsiFactory.inFileContext(getFile).createTemplateDefinition(kind = TemplateDefKind.Class, body = "\n  val field: Int = 2"),
    """class td:
      |  val field: Int = 2""".stripMargin
  )

  def testClassBody2(): Unit = doTest[ScClass](
    ScalaPsiFactory.inFileContext(getFile).createTemplateDefinition(kind = TemplateDefKind.Class, body = "\n  val field: Int = 2", needsBlock = true),
    """class td:
      |  val field: Int = 2
      |end td""".stripMargin
  )

  def testMultilineBody(): Unit = doTest[ScClass](
    ScalaPsiFactory.inFileContext(getFile).createTemplateDefinition(kind = TemplateDefKind.Class, body = "\n  call(3):\n    some_expr\n"),
    """class td:
      |  call(3):
      |    some_expr""".stripMargin
  )
}
