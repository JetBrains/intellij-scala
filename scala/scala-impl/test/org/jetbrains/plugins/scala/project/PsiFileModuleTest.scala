package org.jetbrains.plugins.scala.project

import com.intellij.ide.util.projectWizard.ModuleBuilder
import com.intellij.openapi.module.{JavaModuleType, Module, ModuleType}
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiManager
import com.intellij.testFramework.fixtures.JavaCodeInsightFixtureTestCase
import com.intellij.testFramework.{IndexingTestUtil, PsiTestUtil}
import org.jetbrains.plugins.scala.extensions.inWriteAction
import org.junit.Assert.{assertEquals, assertSame}

/** The module of a file follows the file when it, or one of its directories, moves to another module */
class PsiFileModuleTest extends JavaCodeInsightFixtureTestCase {

  def testMoveFileToAnotherModule(): Unit = {
    val (dirA, moduleA) = addModule("a")
    val (dirB, moduleB) = addModule("b")
    val virtualFile = inWriteAction(dirA.createChildData(this, "A.scala"))
    val file = PsiManager.getInstance(getProject).findFile(virtualFile)
    assertEquals(Some(moduleA), file.module)

    inWriteAction(virtualFile.move(this, dirB))
    assertSame("the PSI file survives the move", file, PsiManager.getInstance(getProject).findFile(virtualFile))
    assertEquals(Some(moduleB), file.module)
  }

  def testMoveDirectoryToAnotherModule(): Unit = {
    val (dirA, moduleA) = addModule("a")
    val (dirB, moduleB) = addModule("b")
    val pkg = inWriteAction(dirA.createChildDirectory(this, "pkg"))
    val virtualFile = inWriteAction(pkg.createChildData(this, "A.scala"))
    val file = PsiManager.getInstance(getProject).findFile(virtualFile)
    assertEquals(Some(moduleA), file.module)

    inWriteAction(pkg.move(this, dirB))
    assertSame("the PSI file survives the move", file, PsiManager.getInstance(getProject).findFile(virtualFile))
    assertEquals(Some(moduleB), file.module)
  }

  private def addModule(name: String): (VirtualFile, Module) = {
    val dir = myFixture.getTempDirFixture.findOrCreateDir(name)
    val module = PsiTestUtil.addModule(getProject, JavaModuleType.getModuleType.asInstanceOf[ModuleType[? <: ModuleBuilder]], name, dir)
    IndexingTestUtil.waitUntilIndexesAreReady(getProject)
    (dir, module)
  }
}
