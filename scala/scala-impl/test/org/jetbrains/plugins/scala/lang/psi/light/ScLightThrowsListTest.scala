package org.jetbrains.plugins.scala.lang.psi.light

import com.intellij.psi.PsiMethod
import org.jetbrains.plugins.scala.base.ScalaLightCodeInsightFixtureTestCase
import org.jetbrains.plugins.scala.lang.psi.api.toplevel.typedef.ScTypeDefinition
import org.jetbrains.plugins.scala.util.runners.{MultipleScalaVersionsJUnit4Runner, RunWithScalaVersions, TestScalaVersion}
import org.junit.Assert.{assertEquals, assertTrue}
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(classOf[MultipleScalaVersionsJUnit4Runner])
@RunWithScalaVersions(Array(TestScalaVersion.Scala_3_10))
final class ScLightThrowsListTest extends ScalaLightCodeInsightFixtureTestCase {

  @Test
  def testThrowsOnConstructorsAndMethods(): Unit = {
    val scalaClass = configureClass(
      """import java.io.IOException
        |class C @throws(classOf[IOException]) () {
        |  @throws[InterruptedException] def this(i: Int) = this()
        |  @throws(classOf[IOException]) @throws[InterruptedException] def read(): Int = 0
        |}
        |""".stripMargin
    )

    val constructors = scalaClass.getConstructors.sortBy(_.getParameterList.getParametersCount)
    assertEquals(2, constructors.length)
    assertEquals(Set("java.io.IOException"), exceptionNames(constructors(0)))
    assertEquals(Set("java.lang.InterruptedException"), exceptionNames(constructors(1)))
    assertEquals(Set("java.io.IOException", "java.lang.InterruptedException"), exceptionNames(javaMethod(scalaClass, "read")))
    val sourceRead = scalaClass.functions.find(_.name == "read").get
    assertTrue(exceptionNames(sourceRead).contains("java.io.IOException"))
  }

  @Test
  def testInvalidAnnotationsDoNotDeclareJavaExceptions(): Unit = {
    val scalaClass = configureClass(
      """import java.io.IOException
        |
        |@throws[IOException] class C(@throws[IOException] val parameter: Int) {
        |  @throws[IOException] lazy val value = 1
        |  @throws(classOf[IOException]) given plain: Int = 2
        |}
        |""".stripMargin
    )

    assertEquals(Set.empty[String], exceptionNames(scalaClass.getConstructors.head))
    Seq("parameter", "value", "plain").foreach { name =>
      assertEquals(name, Set.empty[String], exceptionNames(javaMethod(scalaClass, name)))
    }
    val plainGiven = scalaClass.functions.find(_.name == "plain").get
    assertEquals("given source PSI", Set.empty[String], exceptionNames(plainGiven))
  }

  private def configureClass(code: String): ScTypeDefinition =
    configureScalaFromFileText(code).typeDefinitions.head

  private def javaMethod(scalaClass: ScTypeDefinition, name: String): PsiMethod = {
    val methods = scalaClass.findMethodsByName(name, false)
    assertEquals(name, 1, methods.length)
    methods.head
  }

  private def exceptionNames(method: PsiMethod): Set[String] =
    method.getThrowsList.getReferencedTypes.iterator.map(_.getCanonicalText).toSet
}
