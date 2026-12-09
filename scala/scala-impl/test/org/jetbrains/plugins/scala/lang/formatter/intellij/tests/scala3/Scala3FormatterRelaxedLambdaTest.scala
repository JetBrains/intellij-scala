package org.jetbrains.plugins.scala.lang.formatter.intellij.tests.scala3

import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.psi.{PsiFile, PsiManager}
import org.jetbrains.plugins.scala.ScalaVersion
import org.jetbrains.plugins.scala.extensions.inWriteAction
import org.jetbrains.plugins.scala.project.ScalaModuleSettings
import org.jetbrains.plugins.scala.project.settings.{ScalaCompilerSettings, ScalaCompilerSettingsProfile}

import scala.compiletime.uninitialized

class Scala3FormatterRelaxedLambdaTest extends Scala3FormatterBaseTest {
  override protected def version: ScalaVersion = ScalaVersion.Latest.Scala_3_10

  private var originalCompilerSettings: ScalaCompilerSettings = uninitialized

  override protected def setUp(): Unit = {
    super.setUp()
    ScalaModuleSettings.TestUtils.setModuleScalaVersionForLightTests(getModule, version)
    val profile = ScalaCompilerSettingsProfile.forModule(getModule)
    originalCompilerSettings = profile.getSettings
    profile.setSettings(originalCompilerSettings.copy(additionalCompilerOptions = Seq("-preview")))
  }

  override def tearDown(): Unit = {
    try {
      ScalaCompilerSettingsProfile.forModule(getModule).setSettings(originalCompilerSettings)
      ScalaModuleSettings.TestUtils.setModuleScalaVersionForLightTests(getModule, null)
    } finally super.tearDown()
  }

  override protected def initFile(fileName: String, text: String): PsiFile = inWriteAction {
    val sourceRoot = ModuleRootManager.getInstance(getModule).getSourceRoots.head
    val file = sourceRoot.createChildData(this, fileName)
    VfsUtil.saveText(file, text)
    PsiManager.getInstance(getProject).findFile(file)
  }

  def testReportedExample(): Unit = doTextTest(
    """def firstAbove(xs: List[Int], n: Int): Option[Int] =
      |  xs.map: x => x + 1
      |  .find(_ > n)
      |""".stripMargin,
    """def firstAbove(xs: List[Int], n: Int): Option[Int] =
      |  xs.map: x => x + 1
      |    .find(_ > n)
      |""".stripMargin,
    repeats = 2,
    checkAfterEachIteration = true
  )

  def testSingleCase(): Unit = doTextTest(
    """def firstAbove(xs: List[Int], n: Int): Option[Int] =
      |  xs.map: case x => x + 1
      |  .find(_ > n)
      |""".stripMargin,
    """def firstAbove(xs: List[Int], n: Int): Option[Int] =
      |  xs.map: case x => x + 1
      |    .find(_ > n)
      |""".stripMargin,
    repeats = 2,
    checkAfterEachIteration = true
  )

  def testChainInBraces(): Unit = doTextTest(
    """object Main {
      |  def main(args: Array[String]): Unit = {
      |    Seq(1, 2)
      |      .map: x => x.toString
      |      .map: x => x.toString
      |      .foreach: x => println(x)
      |  }
      |}
      |""".stripMargin
  )

  def testCurriedLambda(): Unit = doTextTest(
    """val result = fun: (x: Int) => y => x + y
      |  .toString
      |""".stripMargin
  )

  def testMultilineBracedBodyInChain(): Unit = doTextTest(
    """def result =
      |  xs.map: x => {
      |    x + 1
      |  }
      |  .find(_ > n)
      |""".stripMargin,
    """def result =
      |  xs.map: x => {
      |      x + 1
      |    }
      |    .find(_ > n)
      |""".stripMargin,
    repeats = 2,
    checkAfterEachIteration = true
  )

  def testMultilineBracedBodyWithLeadingInfix(): Unit = doTextTest(
    """val result = xs.map: x => {
      |  x
      |}
      |++ ys
      |""".stripMargin,
    """val result = xs.map: x => {
      |  x
      |}
      |  ++ ys
      |""".stripMargin,
    repeats = 2,
    checkAfterEachIteration = true
  )

  def testIndentedCaseBodyInChain(): Unit = doTextTest(
    """def result =
      |  xs.collect: case x =>
      |    val y = x + 1
      |    y
      |  .toList
      |""".stripMargin
  )

  def testPolymorphicLambda(): Unit = doTextTest(
    """val result = fun: [T] => (x: T) => x
      |  .toString
      |""".stripMargin
  )

  def testLeadingInfixOperator(): Unit = doTextTest(
    """val result = xs.map: x => x + 1
      |++ ys
      |""".stripMargin,
    """val result = xs.map: x => x + 1
      |  ++ ys
      |""".stripMargin,
    repeats = 2,
    checkAfterEachIteration = true
  )
}
