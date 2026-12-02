package org.jetbrains.plugins.scala.lang.resolveSemanticDb

import com.intellij.openapi.module.Module
import com.intellij.openapi.roots.ModuleRootManager
import org.jetbrains.plugins.scala.ScalacTests
import org.jetbrains.plugins.scala.lang.resolveSemanticDb.configurations.{ReferenceComparisonTestConfig, ReferenceComparisonTestConfig_Scala3_LTS_3_9}
import org.jetbrains.plugins.scala.project.ProjectPsiFileExt
import org.jetbrains.plugins.scala.project.settings.ScalaCompilerSettings
import org.junit.Assert.{assertEquals, assertFalse, assertNotSame, assertSame, assertTrue}
import org.junit.experimental.categories.Category

@Category(Array(classOf[ScalacTests]))
final class ComparisonTestModuleOptionsTest extends ReferenceComparisonTestBase(ReferenceComparisonTestConfig_Scala3_LTS_3_9) {
  private def modulesByFile(testName: String): Map[String, Module] =
    setupFiles(testName).map(file => file.getName -> file.module.get).toMap

  def testJointCompilationSharesOptions(): Unit = {
    val modules = modulesByFile("adhoc-extension")
    assertSame(modules("A.scala"), modules("B.scala"))
    assertTrue(ScalaCompilerSettings.forModule(modules("B.scala")).deprecationWarnings)
  }

  def testNumberedStepsHaveSeparateOptions(): Unit = {
    val modules = modulesByFile("annot-constant")
    val javaModule = modules("Annot_1.java")
    val scalaModule = modules("Test_2.scala")

    assertSame(javaModule, modules("Constants_1.java"))
    assertNotSame(javaModule, scalaModule)
    assertTrue(ScalaCompilerSettings.forModule(scalaModule).deprecationWarnings)
    assertFalse(ScalaCompilerSettings.forModule(javaModule).deprecationWarnings)
  }

  def testSeparateStepsWithIdenticalOptionsAndSiblingFile(): Unit = {
    val modules = modulesByFile("i13586")
    val first = modules("Macro_1.scala")
    val second = modules("Test_2.scala")
    val standalone = modules("i13586.scala")

    assertNotSame(first, second)
    assertNotSame(first, standalone)
    assertNotSame(second, standalone)
    assertTrue(ModuleRootManager.getInstance(second).getDependencies.contains(first))
    assertFalse(ModuleRootManager.getInstance(first).getDependencies.contains(second))
    assertFalse(ModuleRootManager.getInstance(second).getDependencies.contains(standalone))
  }

  def testCompilerVersionsSeparateGroupsWithTheSameOrdinal(): Unit = {
    val dir = ReferenceComparisonTestConfig_Scala3_LTS_3_9.sourcePath.resolve("alphanumeric-infix-operator-compat")
    val groups = ReferenceComparisonTestConfig.compilationGroups(dir)
    assertEquals(
      Seq(Seq("A_1_c3.0.0.scala"), Seq("B_1_c3.1.0.scala"), Seq("C_1_c3.2.0.scala"), Seq("D_1_c3.3.0.scala"),
        Seq("Test3.4_2.scala", "TestFuture_2.scala")),
      groups.map(_.map(_.getFileName.toString))
    )
  }
}
