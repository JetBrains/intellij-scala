package org.jetbrains.plugins.scala.lang.psi.impl.factory

import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.psi.{PsiDocumentManager, PsiElement, PsiFileFactory, PsiManager, PsiTreeChangeAdapter, PsiTreeChangeEvent}
import com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.plugins.scala.lang.psi.impl.ScalaPsiFactory
import org.jetbrains.plugins.scala.{LatestScalaVersions, Scala3Language, ScalaVersion}
import org.jetbrains.plugins.scala.base.ScalaLightCodeInsightFixtureTestCase
import org.jetbrains.plugins.scala.extensions._
import org.jetbrains.plugins.scala.lang.psi.api.ScalaPsiElement
import org.jetbrains.plugins.scala.lang.psi.api.expr.{ScFunctionExpr, ScInfixExpr, ScMethodCall}
import org.jetbrains.plugins.scala.lang.psi.api.statements.ScFunction
import org.jetbrains.plugins.scala.project.{ProjectPsiElementExt, ScalaFeatures, ScalaLanguageLevel}
import org.jetbrains.plugins.scala.lang.psi.types.{PhysicalMethodSignature, ScTypeExt}
import org.jetbrains.plugins.scala.lang.psi.types.recursiveUpdate.ScSubstitutor
import org.jetbrains.plugins.scala.util.ModificationTrackerTester
import org.junit.Assert._

class ScalaPsiFactoryContextTest extends ScalaLightCodeInsightFixtureTestCase {
  override protected def supportedIn(version: ScalaVersion): Boolean = version == LatestScalaVersions.Scala_2_13

  private def lambda(): ScFunctionExpr = {
    val file = configureFromFileText("object O { val f: Int => Int = x => x }")
    file.depthFirst().filterByType[ScFunctionExpr].next()
  }

  def testRepresentedLambdaBody(): Unit = {
    val function = lambda()
    val original = function.result.get
    val generated = ScalaPsiFactory.inPlaceOf(original).createReferenceExpression("x")

    assertSame(function, generated.getContext)
    assertSame(original, generated.child)
    assertSame(original, generated.getDeepSameElementInContext)
    assertSame(function.parameters.head, generated.resolve())
    assertTrue(generated.expectedType().get.equiv(original.expectedType().get))
    assertNotSame(function, generated.getParent)
    assertNotSame(function.getContainingFile, generated.getContainingFile)
    assertSame(original.getPrevSibling, generated.getPrevSibling)
    assertSame(original.getNextSibling, generated.getNextSibling)
    assertEquals(original.getStartOffsetInParent, generated.getStartOffsetInParent)
  }

  def testRepresentedArgumentHasCorrectExpectedType(): Unit = {
    val file = configureFromFileText("object O { def f(a: Int, b: String): Unit = (); f(1, \"\") }")
    val call = file.depthFirst().filterByType[ScMethodCall].next()
    val original = call.argumentExpressions(1)
    val generated = ScalaPsiFactory.inPlaceOf(original).createExpression("???")

    assertTrue(generated.expectedType().get.equiv(original.expectedType().get))
    assertFalse(generated.expectedType().get.equiv(call.argumentExpressions.head.expectedType().get))
  }

  def testInPlaceOfSyntheticElementPreservesOriginalPosition(): Unit = {
    val function = lambda()
    val original = function.result.get
    val first = ScalaPsiFactory.inPlaceOf(original).createExpression("x")
    val second = ScalaPsiFactory.inPlaceOf(first).createReferenceExpression("x")

    assertSame(first, second.child)
    assertSame(original, second.getDeepSameElementInContext)
    assertSame(function.parameters.head, second.resolve())
    assertTrue(second.expectedType().get.equiv(original.expectedType().get))
  }

  def testInContextDoesNotInventARepresentedElement(): Unit = {
    val parent = lambda()
    val generated = ScalaPsiFactory.inContext(parent).createExpression("1")
    assertSame(parent, generated.getContext)
    assertNull(generated.child)
    assertSame(generated, generated.getDeepSameElementInContext)
    assertSame(parent, generated.getContainingFile.getContext)
  }

  def testContextWithoutModuleUsesFileLanguage(): Unit = {
    val file = PsiFileFactory.getInstance(getProject).createFileFromText("A.scala", Scala3Language.INSTANCE, "class A")
    assertTrue(file.module.isEmpty)
    assertTrue(ScalaFeatures.getAttachedScalaFeatures(file).isEmpty)

    for (factory <- Seq(
      ScalaPsiFactory.inFileContext(file),
      ScalaPsiFactory.inContext(file),
      ScalaPsiFactory.inPlaceOf(file.getFirstChild),
    )) {
      assertEquals(ScalaFeatures.defaultScala3, factory.features)
      assertTrue(factory.ifWellFormed(_.createTemplateDefinition("enum Color { case Red }")).isDefined)
    }
  }

  def testFeatureOverrideAndSyntheticFeaturePropagation(): Unit = {
    val original = lambda().result.get
    val originalFactory = ScalaPsiFactory.inPlaceOf(original)
    val features = ScalaFeatures.onlyByVersion(LatestScalaVersions.Scala_3_5)
    val overridden = originalFactory.withFeatures(features)
    val first = overridden.createExpression("(name = 1, age = 2)")
    val secondFactory = ScalaPsiFactory.inPlaceOf(first)

    assertFalse(originalFactory.features.isScala3)
    assertEquals(features, secondFactory.features)
    assertEquals(features, first.features)
    assertSame(original.getContext, first.getContext)
    assertSame(original, first.child)
    assertTrue(secondFactory.createExpression("(name = 2, age = 3)").features.`named tuples`)
    assertFalse(first.features.`new context bounds and givens`)
    assertEquals(ScalaLanguageLevel.Scala_3_5, first.features.languageLevel)
  }

  def testFileContextRemainsDistinctFromFragmentContext(): Unit = {
    val parent: PsiElement = lambda()
    val generated = ScalaPsiFactory.inFileContext(parent).createExpression("1")
    assertSame(parent, generated.getContainingFile.getContext)
    assertNotSame(parent, generated.getContext)
    assertNull(generated.child)

    val detached = ScalaPsiFactory.detached(parent.features)(using getProject).createExpression("1")
    assertNull(detached.getContainingFile.getContext)
  }

  def testAttachedFeaturesTakePrecedenceWithPsiEvents(): Unit = {
    val features = ScalaFeatures.onlyByVersion(LatestScalaVersions.Scala_3_5)
    val factory = ScalaPsiFactory.inContext(lambda()).withFeatures(features).withPsiEvents()
    val expression = inWriteAction { factory.createExpression("(name = 1, age = 2)") }
    val fromElement = expression.features

    assertTrue(expression.getContainingFile.isPhysical)
    assertEquals(features, ScalaPsiFactory.inPlaceOf(expression).features)
    assertEquals(features.languageLevel, fromElement.languageLevel)
    assertTrue(fromElement.`named tuples`)
    assertFalse(fromElement.`new context bounds and givens`)
  }

  def testDetachedAndFeatureOverridesIgnoreContextCarriedByLegacyFeatures(): Unit = {
    val parent = lambda()
    val other = parent.result.get
    val features = other.features
    val detached = ScalaPsiFactory.detached(getProject, features).createExpression("1")
    assertNull(detached.getContainingFile.getContext)
    val contextual = ScalaPsiFactory.inContext(parent).withFeatures(features).createExpression("1")
    assertSame(parent, contextual.getContext)
    assertSame(parent, contextual.getContainingFile.getContext)
  }

  def testOnlyTheExtractedFragmentRepresentsTheOriginal(): Unit = {
    val original = lambda().result.get
    val factory = ScalaPsiFactory.inPlaceOf(original)
    val imported = factory.createImportExpression("p.Foo")
    val templateParents = factory.createTemplateParents("Base")._2
    for (fragment <- Seq(imported, templateParents)) {
      assertSame(original, fragment.getDeepSameElementInContext)
      assertSame(original.getContext, fragment.getContext)
      val wrapper = fragment.getParent.asInstanceOf[ScalaPsiElement]
      assertSame(wrapper, wrapper.getDeepSameElementInContext)
    }
  }

  def testWholeFilePreservesWhitespaceAndNormalizesLineEndings(): Unit = {
    val factory = ScalaPsiFactory.detached(getProject, ScalaFeatures.default)
    val file = factory.createFile("\r\n  class A\r\n")
    assertEquals("\n  class A\n", file.getText)
    assertEquals("\n\n", factory.createNewLine("\n\n").getText)
    assertFalse(file.getViewProvider.supportsSendingPsiEvents)
    assertSame(file, file.getViewProvider.getPsi(file.getLanguage))
    assertNull(file.context)
    assertEquals(factory.features, file.features)
  }

  def testPsiEventsApplyToFilesAndFragmentsAndComposeWithFeatures(): Unit = {
    val original = lambda().result.get
    val factory = ScalaPsiFactory.inPlaceOf(original)
    val features = ScalaFeatures.defaultScala3
    val signature = new PhysicalMethodSignature(factory.createMethod("def f(x: Int): Int = x"), ScSubstitutor.empty)
    for (configured <- Seq(
      factory.withFeatures(features).withPsiEvents(),
      factory.withPsiEvents().withFeatures(features),
    )) inWriteCommandAction {
      val source = "\nenum Color { case Red }\n"
      val file = configured.createFile(source)
      val fragment = configured.createElement[ScFunction]("  def f = 1  ")
      val infix = configured.createExpression("xs map f").asInstanceOf[ScInfixExpr]
      val call = configured.createEquivalentMethodCall(infix)
      assertEquals("xs.map(f)", call.getText)

      val generated = Seq(
        file,
        fragment,
        infix,
        call,
        configured.createTypeElement("Int | String"),
        configured.createIdentifier("x").getPsi,
        configured.members.methodFromSignature(signature, "x"),
      )
      for (element <- generated) {
        val backingFile = element.getContainingFile
        assertTrue(backingFile.getViewProvider.supportsSendingPsiEvents)
        assertTrue(backingFile.isPhysical)
        assertFalse(backingFile.getViewProvider.correspondsToRealFile)
        assertEquals(features, backingFile.features)
        assertSame(original.getContext, backingFile.getContext)
      }
      assertEquals(source, file.getText)
      assertEquals("def f = 1", fragment.getText)
      assertSame(original.getContext, fragment.getContext)
      assertSame(original, fragment.child)
      assertFalse(configured.withPsiEvents(false).createExpression("x").getContainingFile.isPhysical)
    }(using getProject)
  }

  def testEditingGeneratedExpressionSendsPsiEventsWhenEnabled(): Unit = {
    val factory = ScalaPsiFactory.detached(getProject, ScalaFeatures.default)
    for (enabled <- Seq(false, true)) inWriteCommandAction {
      val expression = factory.withPsiEvents(enabled).createExpression("1 + 2").asInstanceOf[ScInfixExpr]
      val file = expression.getContainingFile
      val document = PsiDocumentManager.getInstance(getProject).getDocument(file)
      if (enabled) assertEquals(file.getText, document.getText)

      var notified = false
      PsiManager.getInstance(getProject).addPsiTreeChangeListener(new PsiTreeChangeAdapter {
        override def childReplaced(event: PsiTreeChangeEvent): Unit =
          if (event.getFile eq file) notified = true
      }, getTestRootDisposable)

      expression.right.replace(factory.createExpression("3"))
      assertEquals("1 + 3", expression.getText)
      assertEquals(enabled, notified)
      if (enabled) assertEquals(file.getText, document.getText)
    }(using getProject)
  }

  def testMalformedAndTrailingInputIsRejectedIfWellFormedIsRequired(): Unit = {
    val factory = ScalaPsiFactory.detached(getProject, ScalaFeatures.default)
    assertTrue(factory.ifWellFormed(_.createExpression("if (")).isEmpty)
    assertTrue(factory.ifWellFormed(_.createExpression("1; 2")).isEmpty)
    assertTrue(factory.ifWellFormed(_.createTypeElement("Int; String")).isEmpty)
    assertTrue(factory.ifWellFormed(_.createTypeElement("Map[String, ]")).isEmpty)
    assertEquals("List[Int]", factory.ifWellFormed(_.createTypeElement("List[Int]")).get.getText)
    val twoMethods = "def f = 1; def g = 2"
    assertTrue(factory.ifWellFormed(_.createMethod(twoMethods)).isEmpty)
    assertTrue(factory.ifWellFormed(_.createExpression("1 + 2")).isDefined)
    assertTrue(factory.ifWellFormed(_.createElement[ScInfixExpr]("1 + 2")).isDefined)
    assertTrue(factory.ifWellFormed(_.createElement[ScInfixExpr]("1 + 2; 3")).isEmpty)
    assertTrue(factory.ifWellFormed(_.createElement[ScMethodCall]("foo(1, ")).isEmpty)
    assertTrue(ScalaPsiFactory.attempt(factory.createParameter("")).isEmpty)
    assertTrue(factory.createType("").isEmpty)
    assertEquals("{\n  1\n}", factory.createExpression("{\r\n  1\r\n}").getText)
  }

  def testUnbalancedExpressionTextIsRejectedOnlyIfExact(): Unit = {
    val factory = ScalaPsiFactory.detached(getProject, ScalaFeatures.default)
    // The unterminated string extends to the end of its line, over the closing parenthesis of the wrapper.
    val unbalanced = "{(f(\"abc))}"
    val expression = factory.createExpression(unbalanced)
    assertTrue(expression.getText, expression.getText.startsWith(unbalanced))
    assertNotEquals(unbalanced, expression.getText)
    assertTrue(ScalaPsiFactory.attempt(factory.createExpression(unbalanced, exact = true)).isEmpty)
    assertTrue(factory.tryCreateExpression(unbalanced).isEmpty)
    assertTrue(factory.ifWellFormed(_.createExpression(unbalanced)).isEmpty)

    // The unclosed block extends over the closing parenthesis, too.
    assertTrue(factory.createExpression("{").getText.startsWith("{"))
    assertTrue(factory.tryCreateExpression("{").isEmpty)

    // Other incomplete text is still a single expression with exactly that text.
    for (text <- Seq("foo(1, ", "s\"abc"))
      assertEquals(text.trim, factory.createExpression(text, exact = true).getText)

    assertEquals("1 + 2", factory.createExpression("1 + 2", exact = true).getText)
    // Balanced text that is not a single expression is rejected in both modes.
    assertTrue(ScalaPsiFactory.attempt(factory.createExpression("1; 2")).isEmpty)
    assertTrue(ScalaPsiFactory.attempt(factory.createExpression("1; 2", exact = true)).isEmpty)
  }

  def testExplicitFeaturesReachEveryFragmentFamily(): Unit = {
    val factory = ScalaPsiFactory.inContext(lambda()).withFeatures(ScalaFeatures.defaultScala3)
    val fragments = Seq(
      factory.createMethod("inline def f(x: Int) = x"),
      factory.createParameterClause("(using String)"),
      factory.createImport("import scala.collection.*"),
      factory.createTypeElement("Int | String"),
      factory.createAnnotation("deprecated"),
      factory.createTemplateDefinition("enum Color { case Red }"),
    )
    fragments.foreach { fragment =>
      assertEquals(factory.features, fragment.features)
      assertTrue(fragment.features.isScala3)
    }
  }

  def testIncompleteTopLevelElementIsAvailableForEditorOperations(): Unit = {
    val factory = ScalaPsiFactory.detached(getProject, ScalaFeatures.default)
    val incomplete = factory.createElement[ScFunction]("def f =")
    assertEquals("def f =", incomplete.getText)
    assertTrue(PsiTreeUtil.hasErrorElements(incomplete))
  }

  def testCancellationIsNotACreationFailure(): Unit = {
    val cancellation = new ProcessCanceledException
    try {
      ScalaPsiFactory.attempt(throw cancellation)
      fail("Cancellation must propagate")
    } catch {
      case actual: ProcessCanceledException => assertSame(cancellation, actual)
    }
  }

  def testCreationDoesNotChangeModificationCounters(): Unit = {
    val parent = lambda()
    val factory = ScalaPsiFactory.inContext(parent)
    val tracker = new ModificationTrackerTester(getProject)
    factory.createExpression("1 + 2")
    factory.createTypeElement("List[Int]")
    factory.createParameter("x: Int")
    factory.createMethod("def f(x: Int) = x")
    factory.createImport("import scala.collection.mutable")
    factory.createFile("class A")
    tracker.assertPsiModificationCountNotChanged("creating synthetic PSI with explicit contexts")
  }
}
