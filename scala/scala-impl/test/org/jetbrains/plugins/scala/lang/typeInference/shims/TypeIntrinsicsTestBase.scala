package org.jetbrains.plugins.scala.lang.typeInference.shims

import org.jetbrains.plugins.scala.TypecheckerTests
import org.jetbrains.plugins.scala.base.ScalaLightCodeInsightFixtureTestCase
import org.jetbrains.plugins.scala.lang.psi.api.base.types.ScTypeElement
import org.jetbrains.plugins.scala.lang.psi.impl.ScalaPsiElementFactory
import org.jetbrains.plugins.scala.lang.psi.types.{Context, ScType, ScTypeExt, TypePresentationContext}
import org.jetbrains.plugins.scala.project.ScalaFeatures
import org.junit.Assert.assertEquals
import org.junit.experimental.categories.Category

@Category(Array(classOf[TypecheckerTests]))
abstract class TypeIntrinsicsTestBase extends ScalaLightCodeInsightFixtureTestCase {
  def assertDoesNotReduce(code: String, tpe: String): Unit = assertTypeIs(code, tpe)

  def assertTypeIs(code: String, tpe: String): Unit = {
    val file = ScalaPsiElementFactory.createScalaFileFromText(transformCode(code), ScalaFeatures.onlyByVersion(version))(using getProject)
    val typeElement = file.getLastChild.getLastChild.asInstanceOf[ScTypeElement]
    val actual = typeElement.`type`().toOption.fold("<error>")(_.presentableText(using TypePresentationContext(typeElement), Context.Empty))
    assertEquals(tpe, actual)
  }

  protected def transformCode(code: String): String = code

  def assertConforms(code: String, tpe: String): Unit = {
    val (actual, expected) = actualAndExpectedTypes(code, tpe)
    assert(actual.conforms(expected), s"$actual does not conform to $expected")
  }

  def assertDoesNotConform(code: String, tpe: String): Unit = {
    val (actual, expected) = actualAndExpectedTypes(code, tpe)
    assert(!actual.conforms(expected), s"$actual conforms to $expected")
  }

  private def actualAndExpectedTypes(code: String, tpe: String): (ScType, ScType) = {
    val expected = {
      val file = ScalaPsiElementFactory.createScalaFileFromText(s"type X = $tpe", ScalaFeatures.onlyByVersion(version))(using getProject)
      val typeElement = file.getLastChild.getLastChild.asInstanceOf[ScTypeElement]
      typeElement.`type`().get
    }

    val actual = {
      val file = ScalaPsiElementFactory.createScalaFileFromText(code, ScalaFeatures.onlyByVersion(version))(using getProject)
      val typeElement = file.getLastChild.getLastChild.asInstanceOf[ScTypeElement]
      typeElement.`type`().get
    }

    (actual, expected)
  }
}
