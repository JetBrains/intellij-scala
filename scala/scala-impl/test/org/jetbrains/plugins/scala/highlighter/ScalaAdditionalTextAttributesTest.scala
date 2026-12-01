package org.jetbrains.plugins.scala.highlighter

import com.intellij.openapi.editor.colors.{EditorColorsManager, TextAttributesKey}
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.util.JDOMUtil
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Assertions.{assertEquals, assertFalse, assertNotNull}
import org.junit.jupiter.api.Test

import scala.jdk.CollectionConverters.CollectionHasAsScala
import scala.util.Using

/**
 * Checks that the `additionalTextAttributes` registered in `scalaCommunity.editor.shared` are applied
 * to the bundled color schemes.
 */
@TestApplication
class ScalaAdditionalTextAttributesTest {

  @Test
  def defaultSchemeContainsScalaAttributes(): Unit = assertSchemeContains("Default", "colorSchemes/ScalaDefault.xml")

  @Test
  def darculaSchemeContainsScalaAttributes(): Unit = assertSchemeContains("Darcula", "colorSchemes/ScalaDarcula.xml")

  private def assertSchemeContains(schemeName: String, resourcePath: String): Unit = {
    val scheme = EditorColorsManager.getInstance.getScheme(schemeName)
    assertNotNull(scheme, s"Scheme $schemeName not found")

    val expected = readAttributes(resourcePath)
    assertFalse(expected.isEmpty, s"No attributes in $resourcePath")

    expected.foreach { case (keyName, attributes) =>
      val key = TextAttributesKey.find(keyName)
      assertEquals(attributes, scheme.getAttributes(key), s"$keyName in $schemeName")
    }
  }

  private def readAttributes(resourcePath: String): Seq[(String, TextAttributes)] = {
    val stream = classOf[DefaultHighlighter].getClassLoader.getResourceAsStream(resourcePath)
    assertNotNull(stream, s"Resource $resourcePath not found")

    val root = Using.resource(stream)(JDOMUtil.load)
    root.getChildren("option").asScala.toSeq.map { option =>
      option.getAttributeValue("name") -> new TextAttributes(option.getChild("value"))
    }
  }
}
