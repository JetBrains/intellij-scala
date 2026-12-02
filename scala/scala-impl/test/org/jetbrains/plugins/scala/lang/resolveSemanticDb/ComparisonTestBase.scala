package org.jetbrains.plugins.scala.lang.resolveSemanticDb

import com.intellij.openapi.module.{Module, ModuleManager}
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.{ModuleRootManager, ModuleRootModificationUtil}
import com.intellij.psi.PsiFile
import com.intellij.testFramework.LightProjectDescriptor
import org.jetbrains.plugins.scala.ScalaVersion
import org.jetbrains.plugins.scala.base.ScalaLightCodeInsightFixtureTestCase
import org.jetbrains.plugins.scala.extensions.inWriteAction
import org.jetbrains.plugins.scala.lang.resolveSemanticDb.configurations.ReferenceComparisonTestConfig
import org.jetbrains.plugins.scala.lang.resolveSemanticDb.configurations.ReferenceComparisonTestConfig.MainStep
import org.jetbrains.plugins.scala.project.{ModuleExt, ModuleProjectModelExt}

abstract class ComparisonTestBase(config: ReferenceComparisonTestConfig) extends ScalaLightCodeInsightFixtureTestCase {
  override protected def supportedIn(version: ScalaVersion): Boolean = version == config.scalaTargetVersion

  def doTest(testName: String, succeeds: Boolean): Unit

  override protected def getProjectDescriptor: LightProjectDescriptor = new MyProjectDescriptor {
    override def tuneModule(main: Module, project: Project): Unit = {
      super.tuneModule(main, project)

      val roots = ModuleRootManager.getInstance(main)
      val sourceRootUrl = roots.getSourceRootUrls.head
      val libraries = main.libraries
      val manager = ModuleManager.getInstance(project)
      val modules = config.moduleNamesByStep.map { case (step, name) =>
        val module = inWriteAction(manager.newNonPersistentModule(name, main.getModuleTypeName))
        val url = s"$sourceRootUrl/$name"
        ModuleRootModificationUtil.updateModel(module, model => {
          model.addContentEntry(url).addSourceFolder(url, false)
          model.setSdk(roots.getSdk)
          libraries.foreach(model.addLibraryEntry)
        })
        if (step.options.nonEmpty) module.configureScalaCompilerSettingsFrom("SemanticDB", step.options, project)
        step -> module
      }.updated(MainStep, main)

      val dependencies = for {
        files <- config.sourcesByTest.valuesIterator
        steps = files.map(_.step).distinct
        from <- steps
        to <- steps if from.dependsOn(to)
      } yield (modules(from), modules(to))
      dependencies.toSet.foreach { case (from, to) => ModuleRootModificationUtil.addDependency(from, to) }
    }
  }

  protected def setupFiles(testName: String): Seq[PsiFile] = {
    val sources = config.sourcesByTest.getOrElse(testName, throw new AssertionError(s"Couldn't find any sources for '$testName'"))
    sources.map { source =>
      val path = config.moduleNamesByStep.get(source.step).fold(source.path)(name => s"$name/${source.path}")
      myFixture.addFileToProject(path, source.text)
    }
  }
}
