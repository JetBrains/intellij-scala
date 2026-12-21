package org.jetbrains.plugins.scala.intelliLang.injection

import com.intellij.codeInsight.actions.ReformatCodeProcessor
import com.intellij.lang.ASTNode
import com.intellij.lang.injection.InjectedLanguageManager
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.progress.EmptyProgressIndicator
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.util.registry.Registry
import com.intellij.psi.{PsiDocumentManager, PsiElement, PsiFile}
import com.intellij.psi.impl.source.codeStyle.PreFormatProcessor
import com.intellij.testFramework.{EdtTestUtil, ServiceContainerUtil}
import org.jetbrains.plugins.scala.ScalaVersion
import org.jetbrains.plugins.scala.lang.psi.ElementTracer
import org.junit.Assert.*

import java.util.concurrent.ConcurrentLinkedQueue
import scala.jdk.CollectionConverters.*

class ScalaReformatInjectionTest extends InjectionInBodyTestBase {

  override protected def supportedIn(version: ScalaVersion): Boolean =
    version == ScalaVersion.Latest.Scala_3

  override def runInDispatchThread(): Boolean = false

  def testFormattingFindsNamedArgumentInjectionOnFirstPass(): Unit = {
    val file = myFixture.addFileToProject("Annotated.scala", annotatedCalls)
    val injectedText = recordInjectedFormatting(file)

    assertTrue(new ReformatCodeProcessor(file, false).processFilesUnderProgress(new EmptyProgressIndicator))

    assertEquals(List("val first = 1", "val second = 2"), injectedText.asScala.toList.sorted)
  }

  def testFormattingSelectionOnlyProcessesSelectedInjection(): Unit = {
    val source = annotatedCalls
    val file = myFixture.addFileToProject("Selected.scala", source)
    val injectedText = recordInjectedFormatting(file)
    val selectionStart = source.indexOf("  run(code = \"val second")
    val selectionEnd = source.indexOf('\n', selectionStart)
    val selection = new TextRange(selectionStart, selectionEnd)

    assertTrue(new ReformatCodeProcessor(file, Array(selection)).processFilesUnderProgress(new EmptyProgressIndicator))

    assertEquals(List("val second = 2"), injectedText.asScala.toList)
  }

  def testFormattingDiscoversAnnotationAddedInUncommittedDocument(): Unit = {
    val file = myFixture.addFileToProject("Edited.scala", annotatedCalls.replace("@Language(\"Scala\") ", ""))
    val injectedText = recordInjectedFormatting(file)
    val documentManager = PsiDocumentManager.getInstance(getProject)
    EdtTestUtil.runInEdtAndWait(() => {
      val document = documentManager.getDocument(file)
      val edit: Runnable = () => document.setText(annotatedCalls)
      WriteCommandAction.runWriteCommandAction(getProject, edit)
      assertFalse(documentManager.isCommitted(document))
    })

    assertTrue(new ReformatCodeProcessor(file, false).processFilesUnderProgress(new EmptyProgressIndicator))

    assertEquals(List("val first = 1", "val second = 2"), injectedText.asScala.toList.sorted)
  }

  def testFormattingResolvesExtensionArgumentOffEdt(): Unit = {
    val file = myFixture.addFileToProject("Extension.scala",
      """
        |object Example {
        |  class Runner
        |  extension (r: Runner) def run(code: String): Unit = ()
        |  val runner = new Runner
        |  runner.run(code = "val marker = 1")
        |}
        |""".stripMargin
    )

    val app = ApplicationManager.getApplication
    val resolutions = new ConcurrentLinkedQueue[(Boolean, Boolean)]
    ServiceContainerUtil.replaceService(app, classOf[ElementTracer], new ElementTracer {
      override def trace(element: PsiElement, reason: String, start: Boolean): Unit = {
        if (start && reason == "Resolve" && element.getContainingFile == file && element.textMatches("code") &&
          Thread.currentThread().getStackTrace.exists(_.getClassName.contains("ScalaLanguageInjector"))) {
          resolutions.add((app.isDispatchThread, app.isWriteAccessAllowed))
        }
      }
    }, getTestRootDisposable)
    Registry.get("scala.highlighting.tracing").setValue(true, getTestRootDisposable)

    assertTrue(new ReformatCodeProcessor(file, false).processFilesUnderProgress(new EmptyProgressIndicator))

    assertFalse("Formatting must exercise injection-related resolution of the cold named argument", resolutions.isEmpty)
    resolutions.asScala.foreach { case (edt, writeAccess) =>
      assertFalse("Injection-related resolution on the EDT", edt)
      assertFalse("Injection-related resolution under a write action", writeAccess)
    }
  }

  private def annotatedCalls: String =
    s"""
       |$LanguageAnnotationDef
       |object Example {
       |  def run(@Language("Scala") code: String): Unit = ()
       |  run(code = "val first = 1")
       |  run(code = "val second = 2")
       |}
       |""".stripMargin

  private def recordInjectedFormatting(file: PsiFile): ConcurrentLinkedQueue[String] = {
    val injectedText = new ConcurrentLinkedQueue[String]
    val injectionManager = InjectedLanguageManager.getInstance(getProject)
    PreFormatProcessor.EP_NAME.getPoint.registerExtension(
      new PreFormatProcessor {
        override def process(node: ASTNode, range: TextRange): TextRange = {
          val processedFile = node.getPsi.getContainingFile
          val host = injectionManager.getInjectionHost(processedFile)
          if (host != null && host.getContainingFile == file) {
            injectedText.add(processedFile.getText)
          }
          range
        }
      },
      getTestRootDisposable
    )
    injectedText
  }
}
