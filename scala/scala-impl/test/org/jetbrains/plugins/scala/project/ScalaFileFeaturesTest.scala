package org.jetbrains.plugins.scala.project

import com.intellij.ide.highlighter.HighlighterFactory
import com.intellij.ide.util.projectWizard.ModuleBuilder
import com.intellij.openapi.module.{JavaModuleType, ModuleType}
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.psi.StringEscapesTokenTypes
import com.intellij.testFramework.fixtures.JavaCodeInsightFixtureTestCase
import com.intellij.testFramework.{IndexingTestUtil, PsiTestUtil}
import org.jetbrains.plugins.scala.ScalaVersion
import org.jetbrains.plugins.scala.base.libraryLoaders.MockScalaSDKLoader
import org.jetbrains.plugins.scala.compiler.data.CompileOrder
import org.jetbrains.plugins.scala.lang.lexer.ScalaTokenTypes
import org.jetbrains.plugins.scala.project.settings.{ScalaCompilerConfiguration, ScalaCompilerSettings}
import org.junit.Assert.{assertEquals, assertTrue}

/** The lexer, the parser and PSI get the same features for a file, from [[ScalaFileFeatures]] */
class ScalaFileFeaturesTest extends JavaCodeInsightFixtureTestCase {

  private val text = "object A { val s = raw\"\\u0023\" }"

  /** Nothing is pushed for directories outside the source roots, but the files there have the module's features */
  def testLexerUsesModuleFeaturesOutsideSourceRoots(): Unit = {
    val dir = myFixture.getTempDirFixture.findOrCreateDir("source3")
    val module = PsiTestUtil.addModule(getProject, JavaModuleType.getModuleType.asInstanceOf[ModuleType[? <: ModuleBuilder]], dir.getName, dir)
    ModuleRootModificationUtil.updateModel(module, model => {
      val entry = model.getContentEntries.head
      entry.getSourceFolders.foreach(entry.removeSourceFolder)
    })
    new MockScalaSDKLoader().init(using module, ScalaVersion.Latest.Scala_2_13)
    ScalaCompilerConfiguration.instanceIn(getProject).configureSettingsForModule(module, "test",
      ScalaCompilerSettings.fromOptions(Seq("-Xsource:3-cross"), CompileOrder.Mixed))
    IndexingTestUtil.waitUntilIndexesAreReady(getProject)

    val file = myFixture.addFileToProject("source3/A.scala", text)
    assertEquals(None, ScalaFeaturePusher.getFeatures(file).filter(_.noUnicodeEscapesInRawStrings))
    assertTrue("features of the file", ScalaFileFeatures.instance.features(file).exists(_.noUnicodeEscapesInRawStrings))

    val highlighter = HighlighterFactory.createHighlighter(getProject, file.getVirtualFile)
    highlighter.setText(text)
    val tokenType = highlighter.createIterator(text.indexOf('\\')).getTokenType
    assertEquals("no unicode escapes in raw strings", ScalaTokenTypes.tINTERPOLATED_STRING, tokenType)
    assertTrue(tokenType != StringEscapesTokenTypes.VALID_STRING_ESCAPE_TOKEN)
  }
}
