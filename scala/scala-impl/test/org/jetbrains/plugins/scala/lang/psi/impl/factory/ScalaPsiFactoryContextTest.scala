package org.jetbrains.plugins.scala.lang.psi.impl.factory

import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.psi.PsiElement
import com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.plugins.scala.{LatestScalaVersions, ScalaVersion}
import org.jetbrains.plugins.scala.base.ScalaLightCodeInsightFixtureTestCase
import org.jetbrains.plugins.scala.extensions._
import org.jetbrains.plugins.scala.lang.psi.api.ScalaPsiElement
import org.jetbrains.plugins.scala.lang.psi.api.expr.{ScFunctionExpr, ScMethodCall, ScReferenceExpression}
import org.jetbrains.plugins.scala.lang.psi.api.statements.ScFunction
import org.jetbrains.plugins.scala.lang.psi.impl.{ScalaPsiElementFactory, ScalaPsiFactory}
import org.jetbrains.plugins.scala.project.{ProjectPsiElementExt, ScalaFeatures, ScalaFeaturesProvider, ScalaLanguageLevel}
import org.jetbrains.plugins.scala.lang.psi.types.ScTypeExt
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

    val legacy = ScalaPsiElementFactory.createExpressionWithContextFromText("x", function, original)
      .asInstanceOf[ScReferenceExpression]
    assertSame(legacy.resolve(), generated.resolve())
    assertSame(legacy.getContext, generated.getContext)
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

    val legacy = ScalaPsiElementFactory.createExpressionWithContextFromText("???", original.getContext, original)
    assertTrue(generated.expectedType().get.equiv(legacy.expectedType().get))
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

  def testDetachedAndFeatureOverridesIgnoreContextCarriedByLegacyFeatures(): Unit = {
    val parent = lambda()
    val other = parent.result.get
    val wrapped = ScalaFeaturesProvider.forPsiOrDefault(other)
    val detached = ScalaPsiFactory.detached(getProject, wrapped).createExpression("1")
    assertNull(detached.getContainingFile.getContext)
    val contextual = ScalaPsiFactory.inContext(parent).withFeatures(wrapped).createExpression("1")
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

  def testFileOptionsPreserveWhitespaceAndForwardEventSystem(): Unit = {
    val factory = ScalaPsiFactory.detached(getProject, ScalaFeatures.default)
    val text = "\nclass A\n"
    val legacy = ScalaPsiElementFactory.createScalaFileFromText(text, factory.features)(using getProject)
    assertEquals("class A", legacy.getText)
    assertEquals(text, factory.createFile(text).getText)
    assertEquals(legacy.getText, factory.createFile(text, ScalaPsiFactory.FileOptions(trimText = true)).getText)
    val file = inWriteAction {
      factory.createFile(text, ScalaPsiFactory.FileOptions(trimText = true, eventSystemEnabled = true))
    }
    assertEquals("class A", file.getText)
    assertTrue(file.isPhysical)
    assertSame(file, file.getViewProvider.getPsi(file.getLanguage))
    assertNull(file.context)
    assertEquals(factory.features, file.features)
  }

  def testMalformedAndTrailingInputIsRejected(): Unit = {
    val factory = ScalaPsiFactory.detached(getProject, ScalaFeatures.default)
    assertTrue(factory.tryCreateExpression("if (").isEmpty)
    assertTrue(factory.tryCreateExpression("1; 2").isEmpty)
    assertTrue(factory.tryCreateTypeElement("Int; String").isEmpty)
    assertEquals("List[Int]", factory.tryCreateTypeElement("List[Int]").get.getText)
    val twoMethods = "def f = 1; def g = 2"
    val legacy = ScalaPsiElementFactory.createMethodFromText(twoMethods, factory.features)(using getProject)
    assertEquals("def f = 1", legacy.getText)
    assertTrue(ScalaPsiFactory.attempt(factory.createMethod(twoMethods)).isEmpty)
    assertTrue(factory.tryCreateExpression("1 + 2").isDefined)
    assertTrue(ScalaPsiFactory.attempt(factory.createParameter("")).isEmpty)
    assertEquals("{\n  1\n}", factory.createExpression("{\r\n  1\r\n}").getText)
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
