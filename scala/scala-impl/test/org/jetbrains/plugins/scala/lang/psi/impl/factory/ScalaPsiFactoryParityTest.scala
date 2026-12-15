package org.jetbrains.plugins.scala.lang.psi.impl.factory

import com.intellij.psi.PsiElement
import com.intellij.psi.impl.DebugUtil
import org.jetbrains.plugins.scala.{LatestScalaVersions, ScalaVersion}
import org.jetbrains.plugins.scala.base.ScalaLightCodeInsightFixtureTestCase
import org.jetbrains.plugins.scala.lang.parser.parsing.top.TmplDef
import org.jetbrains.plugins.scala.lang.psi.api.expr._
import org.jetbrains.plugins.scala.lang.psi.api.statements._
import org.jetbrains.plugins.scala.lang.psi.api.toplevel.typedef._
import org.jetbrains.plugins.scala.lang.psi.impl.{ScalaMemberFactory, ScalaPsiElementFactory as Legacy, ScalaPsiFactory}
import org.jetbrains.plugins.scala.lang.psi.types.{Context, ExtensionSignatureInfo, PhysicalMethodSignature, ScTypeExt, TypePresentationContext}
import org.jetbrains.plugins.scala.lang.psi.types.recursiveUpdate.ScSubstitutor
import org.jetbrains.plugins.scala.project.{ProjectContext, ScalaFeatures}
import org.junit.Assert._

private[factory] object ScalaPsiFactoryParity {
  def assertSameTree(expected: PsiElement, actual: PsiElement): Unit = {
    assertNotNull("expected PSI", expected)
    assertNotNull("new factory result", actual)
    assertEquals("returned PSI class", expected.getClass, actual.getClass)
    assertEquals("returned PSI text", expected.getText, actual.getText)
    assertEquals("returned PSI tree", DebugUtil.psiToString(expected, true), DebugUtil.psiToString(actual, true))
  }
}

/** A case compares the returned fragment, including its leaves, whitespace and error nodes.
  * Context, resolution and intentionally different failure behavior have explicit assertions in ScalaPsiFactoryContextTest.
  */
abstract class ScalaPsiFactoryParityTestBase extends ScalaLightCodeInsightFixtureTestCase {
  protected implicit def projectContext: ProjectContext = getProject
  protected lazy val place = configureFromFileText("object Owner { val anchor = 1 }")
  protected lazy val factory = ScalaPsiFactory.inFileContext(place)
  protected def features: ScalaFeatures = factory.features

  protected def samePsi(legacy: PsiElement, actual: PsiElement): Unit = {
    ScalaPsiFactoryParity.assertSameTree(legacy, actual)
    assertSame("synthetic file context", place, actual.getContainingFile.getContext)
    assertEquals("features attached to the generated file", Some(features),
      ScalaFeatures.getAttachedScalaFeatures(actual.getContainingFile))
  }

  def testCreateFile(): Unit =
    samePsi(
      Legacy.createScalaFileFromText("object A", features),
      factory.createFile("object A"),
    )

  def testCreateExpression(): Unit =
    samePsi(
      Legacy.createExpressionFromText("a + b", features),
      factory.createExpression("a + b"),
    )

  def testCreateTypeElement(): Unit =
    samePsi(
      Legacy.createTypeElementFromText("List[A]", features),
      factory.createTypeElement("List[A]"),
    )

  def testCreateMethod(): Unit =
    samePsi(
      Legacy.createMethodFromText("def f(x: Int) = x", features),
      factory.createMethod("def f(x: Int) = x"),
    )

  def testCreateDefinition(): Unit =
    samePsi(
      Legacy.createDefinitionWithContext("def f = 42", place, null),
      factory.createDefinition("def f = 42"),
    )

  def testCreateDeclaration(): Unit =
    samePsi(
      Legacy.createDeclarationFromText("def f: Int", place, null),
      factory.createDeclaration("def f: Int"),
    )

  def testCreateTypeAlias(): Unit =
    samePsi(
      Legacy.createTypeAliasDefinitionFromText("type Alias = String", place, null),
      factory.createTypeAlias("type Alias = String"),
    )

  def testCreateAbstractTypeAlias(): Unit =
    samePsi(
      Legacy.createDeclarationFromText("type A <: AnyRef", place, null),
      factory.createTypeAlias("type A <: AnyRef"),
    )

  def testCreateTypeAliasDefinition(): Unit =
    samePsi(
      Legacy.createTypeAliasDefinitionFromText("type Alias[T] = List[T]", place, null),
      factory.createTypeAliasDefinition("type Alias[T] = List[T]"),
    )

  def testCreateTypeDefinition(): Unit =
    samePsi(
      Legacy.createTypeDefinitionWithContext("trait T", place, null),
      factory.createTypeDefinition("trait T"),
    )

  def testCreateTemplateDefinition(): Unit =
    samePsi(
      Legacy.createTemplateDefinitionFromText("class A", place, null),
      factory.createTemplateDefinition("class A"),
    )

  def testCreatePatternType(): Unit =
    samePsi(
      Legacy.createTypedPatternFromText("List[t]", place, null),
      factory.createPatternType("List[t]"),
    )

  def testCreateObject(): Unit =
    samePsi(
      Legacy.createObjectWithContext("object O", place, null),
      factory.createObject("object O"),
    )

  def testCreateImport(): Unit =
    samePsi(
      Legacy.createImportFromText("import p.Foo", place),
      factory.createImport("import p.Foo"),
    )

  def testCreateImportExpression(): Unit =
    samePsi(
      Legacy.createImportExprFromText("p.type.Foo", place),
      factory.createImportExpression("p.type.Foo"),
    )

  def testCreateReferenceExpression(): Unit =
    samePsi(
      Legacy.createReferenceExpressionFromText("obj.value"),
      factory.createReferenceExpression("obj.value"),
    )

  def testCreateStableReference(): Unit =
    samePsi(
      Legacy.createReferenceFromText("p.Foo", place, null),
      factory.createStableReference("p.Foo"),
    )

  def testCreatePattern(): Unit =
    samePsi(
      Legacy.createPatternFromText("Some(x)", features),
      factory.createPattern("Some(x)"),
    )

  def testCreateParameter(): Unit =
    samePsi(
      Legacy.createParameterFromText("x: Int", features),
      factory.createParameter("x: Int"),
    )

  def testCreateClassParameter(): Unit =
    samePsi(
      Legacy.createClassParameterFromText("val x: Int", features),
      factory.createClassParameter("val x: Int"),
    )

  def testCreateLambdaParameter(): Unit =
    samePsi(
      Legacy.createFunctionParameterFromText("x: Int"),
      factory.createLambdaParameter("x: Int"),
    )

  def testCreateParameterClause(): Unit =
    samePsi(
      Legacy.createClauseFromText("(x: Int)", features),
      factory.createParameterClause("(x: Int)"),
    )

  def testCreateParameterClauses(): Unit =
    samePsi(
      Legacy.createParamClausesWithContext("(x: Int)(y: String)", place, null),
      factory.createParameterClauses("(x: Int)(y: String)"),
    )

  def testCreateClassParameterClauses(): Unit =
    samePsi(
      Legacy.createClassParamClausesWithContext("(val x: Int)", place),
      factory.createClassParameterClauses("(val x: Int)"),
    )

  def testCreateTypeParameter(): Unit =
    samePsi(
      Legacy.createTypeParameterFromText("A <: AnyRef", features),
      factory.createTypeParameter("A <: AnyRef"),
    )

  def testCreateTypeParameterClause(): Unit =
    samePsi(
      Legacy.createTypeParameterClauseFromTextWithContext("[A <: AnyRef]", place, null),
      factory.createTypeParameterClause("[A <: AnyRef]"),
    )

  def testCreateContextBound(): Unit =
    samePsi(
      Legacy.createContextBoundFromText("Ordering", place, null),
      factory.createContextBound("Ordering"),
    )

  def testCreateParameterType(): Unit =
    samePsi(
      Legacy.createParameterTypeFromText("Int", features),
      factory.createParameterType("Int"),
    )

  def testCreateAnnotation(): Unit =
    samePsi(
      Legacy.createAnAnnotation("deprecated", features),
      factory.createAnnotation("deprecated"),
    )

  def testCreateConstructorInvocation(): Unit =
    samePsi(
      Legacy.createConstructorFromText("Foo(1)(2)", place, null),
      factory.createConstructorInvocation("Foo(1)(2)"),
    )

  def testCreateSelfInvocation(): Unit =
    samePsi(
      Legacy.createSelfInvocationFromText("this(1)", place, null),
      factory.createSelfInvocation("this(1)"),
    )

  def testCreateBlockWithoutBraces(): Unit =
    samePsi(
      Legacy.createBlockExpressionWithoutBracesFromText("val a = 1\na + 2", features),
      factory.createBlockWithoutBraces("val a = 1\na + 2"),
    )

  def testCreateModifier(): Unit =
    samePsi(
      Legacy.createModifierFromText("final"),
      factory.createModifier("final"),
    )

  def testCreateWhitespace(): Unit =
    samePsi(
      Legacy.createWhitespace("  "),
      factory.createWhitespace("  "),
    )

  def testCreateNewLine(): Unit =
    samePsi(
      Legacy.createNewLine("\n\n"),
      factory.createNewLine("\n\n"),
    )

  def testCreateComment(): Unit =
    samePsi(
      Legacy.createCommentFromText("// hello"),
      factory.createComment("// hello"),
    )

  def testCreateScalaDocComment(): Unit =
    samePsi(
      Legacy.createScalaDocComment("/** hello */"),
      factory.createScalaDocComment("/** hello */"),
    )

  def testCreateDirectiveValue(): Unit =
    samePsi(
      Legacy.createDirectiveValueFromText("lib", features),
      factory.createDirectiveValue("lib"),
    )

  def testCreateDocReference(): Unit =
    samePsi(
      Legacy.createDocReferenceFromText("p.Foo", place, null),
      factory.createDocReference("p.Foo"),
    )

  def testCreateLambdaParameterClause(): Unit =
    samePsi(
      Legacy.createClauseForFunctionExprFromText("(x: Int)", features),
      factory.createLambdaParameterClause("(x: Int)"),
    )

  def testCreateScalaDocMonospaceSyntax(): Unit =
    samePsi(
      Legacy.createScalaDocMonospaceSyntaxFromText("hello"),
      factory.createScalaDocMonospaceSyntax("hello"),
    )

  def testCreateScalaDocLinkSyntax(): Unit =
    samePsi(
      Legacy.createScalaDocLinkSyntaxFromText("p.Foo"),
      factory.createScalaDocLinkSyntax("p.Foo"),
    )

  def testCreateScalaDocSimpleData(): Unit =
    samePsi(
      Legacy.createScalaDocSimpleData("hello"),
      factory.createScalaDocSimpleData("hello"),
    )

  def testCreateScalaDocLinkValue(): Unit =
    samePsi(
      Legacy.createScalaDocLinkValue("p.Foo"),
      factory.createScalaDocLinkValue("p.Foo"),
    )

  def testCreateXmlEndTag(): Unit =
    samePsi(
      Legacy.createXmlEndTag("tag"),
      factory.createXmlEndTag("tag"),
    )

  def testCreateInterpolatedStringPrefix(): Unit =
    samePsi(
      Legacy.createInterpolatedStringPrefix("raw"),
      factory.createInterpolatedStringPrefix("raw"),
    )

  def testParseScalaDocComment(): Unit =
    samePsi(
      Legacy.createElementFromText[ScClass]("/**\nhello\n*/ class C", features).docComment.get,
      factory.parseScalaDocComment("hello"),
    )

  def testCreateNewLineNode(): Unit =
    samePsi(
      Legacy.createNewLineNode("\n").getPsi,
      factory.createNewLineNode("\n").getPsi,
    )

  def testCreateIdentifier(): Unit =
    samePsi(
      Legacy.createIdentifier("type").getPsi,
      factory.createIdentifier("type").getPsi,
    )

  def testCreateXmlStartTag(): Unit =
    samePsi(
      Legacy.createXmlStartTag("tag", " n=\"1\""),
      factory.createXmlStartTag("tag", " n=\"1\""),
    )

  def testCreateScalaDocHeaderElement(): Unit =
    samePsi(
      Legacy.createScalaDocHeaderElement(2),
      factory.createScalaDocHeaderElement(2),
    )

  def testCreateMatch(): Unit =
    samePsi(
      Legacy.createMatch("x", Seq("case _ => 1"), features),
      factory.createMatch("x", Seq("case _ => 1")),
    )

  def testCreateStringLiteral(): Unit =
    samePsi(
      Legacy.createStringLiteralFromText("\"hello\"", features),
      factory.createStringLiteral("\"hello\""),
    )

  def testCreateSemicolon(): Unit =
    samePsi(
      Legacy.createSemicolon,
      factory.createSemicolon(),
    )

  def testCreateColon(): Unit =
    samePsi(
      Legacy.createColon,
      factory.createColon(),
    )

  def testCreateComma(): Unit =
    samePsi(
      Legacy.createComma,
      factory.createComma(),
    )

  def testCreateLBrace(): Unit =
    samePsi(
      Legacy.createLBrace,
      factory.createLBrace(),
    )

  def testCreateRBrace(): Unit =
    samePsi(
      Legacy.createRBrace,
      factory.createRBrace(),
    )

  def testCreateWithKeyword(): Unit =
    samePsi(
      Legacy.createWithKeyword,
      factory.createWithKeyword(),
    )

  def testCreateWildcardPattern(): Unit =
    samePsi(
      Legacy.createWildcardPattern,
      factory.createWildcardPattern(),
    )

  def testCreateScalaDocWhiteSpaceWithNewLine(): Unit =
    samePsi(
      Legacy.createScalaDocWhiteSpaceWithNewLine,
      factory.createScalaDocWhiteSpaceWithNewLine(),
    )

  def testCreateScalaDocLeadingAsterisk(): Unit =
    samePsi(
      Legacy.createScalaDocLeadingAsterisk,
      factory.createScalaDocLeadingAsterisk(),
    )

  def testCreateWildcardNode(): Unit =
    samePsi(
      Legacy.createWildcardNode(features).getPsi,
      factory.createWildcardNode().getPsi,
    )

  def testCreateEmptyModifierList(): Unit =
    samePsi(
      Legacy.createEmptyModifierList(place),
      factory.createEmptyModifierList(),
    )

  def testCreateClassParameterClause(): Unit =
    samePsi(
      Legacy.createEmptyClassParamClauseWithContext(place),
      factory.createClassParameterClause(),
    )

  def testCreateElement(): Unit =
    samePsi(
      Legacy.createElementFromText[ScFunction]("def f =", features),
      factory.createElement[ScFunction]("def f ="),
    )

  def testParseElement(): Unit =
    samePsi(
      Legacy.createElementWithContext[ScClass]("class C", place, null)(TmplDef.parse(using _)),
      factory.parseElement[ScClass]("class C")(TmplDef.parse(using _)),
    )

  def testCreateTemplateDefinitionFromParts(): Unit = {
    val body = "\n  val x = 1\n"
    samePsi(
      Legacy.TemplateDefinitionBuilder(Legacy.TemplateDefKind.Object, place, name = "Test", body = body, forceBraces = true).createTemplateDefinition(),
      factory.createTemplateDefinition(ScalaPsiFactory.TemplateDefKind.Object, "Test", body, forceBraces = true),
    )
  }

  def testCreateTemplateBody(): Unit =
    samePsi(
      Legacy.createTemplateBody(isGiven = false, features),
      factory.createTemplateBody(),
    )

  def testCreateTemplateBodyWithMember(): Unit =
    samePsi(
      Legacy.createBodyFromMember("val x = 1", isGiven = false, features),
      factory.createTemplateBodyWithMember("val x = 1", isGiven = false),
    )

  def testCreateBracedBlock(): Unit = {
    val expr = factory.createExpression("1 + 2")
    samePsi(
      Legacy.createBlockFromExpr(expr, features),
      factory.createBracedBlock(expr),
    )
  }

  def testCreateLambdaBlock(): Unit = {
    val expr = factory.createElement[ScFunctionExpr]("x => x + 1")
    samePsi(
      Legacy.createAnonFunBlockFromFunExpr(expr, features),
      factory.createLambdaBlock(expr),
    )
  }

  def testCreateBlockFromExpression(): Unit = {
    val expr = factory.createExpression("f()")
    samePsi(
      Legacy.createBlockWithGivenExpression(expr, features),
      factory.createBlock(expr),
    )
  }

  def testCreateBlockFromExpressions(): Unit = {
    val exprs = Seq("a()", "b()").map(factory.createExpression)
    samePsi(
      Legacy.createBlockWithGivenExpressions(exprs, features),
      factory.createBlock(exprs),
    )
  }

  def testCreateForBinding(): Unit = {
    val expr = factory.createExpression("1")
    samePsi(
      Legacy.createForBinding("x", expr, "Int"),
      factory.createForBinding("x", expr, "Int"),
    )
  }

  def testCreatePatternDefinition(): Unit = {
    val expr = factory.createExpression("1")
    samePsi(
      Legacy.createPatternDefinition("x", "Int", expr, features, "final"),
      factory.createPatternDefinition("x", "Int", expr, "final"),
    )
  }

  def testCreateValueOrVariable(): Unit = {
    val expr = factory.createExpression("1")
    samePsi(
      Legacy.createDeclaration("x", "Int", false, expr, features),
      factory.createValueOrVariable("x", "Int", false, expr),
    )
  }

  def testCreateValueOrVariableFromOptions(): Unit = {
    val expr = factory.createExpression("1")
    samePsi(
      Legacy.createDeclaration("x", "", true, expr, features),
      factory.createValueOrVariable("x", None, true, Some(expr)),
    )
  }

  def testCreateValueOrVariableFromType(): Unit = {
    implicit val tpc: TypePresentationContext = TypePresentationContext(place)
    val tpe = factory.createTypeElement("Int").`type`().toOption.get
    samePsi(
      Legacy.createDeclaration(tpe, "x", false, "1", features),
      factory.createValueOrVariable(tpe, "x", false, "1"),
    )
  }

  def testCreateValFromParameter(): Unit = {
    val param = factory.createClassParameter("var x: Int")
    samePsi(
      Legacy.createValFromVarDefinition(param),
      factory.createVal(param),
    )
  }

  def testCreateValFromVariable(): Unit = {
    val variable = factory.createElement[ScVariable]("var x = 1")
    samePsi(
      Legacy.createValFromVarDefinition(variable),
      factory.createVal(variable),
    )
  }

  def testCreateVar(): Unit = {
    val value = factory.createElement[ScValue]("val x = 1")
    samePsi(
      Legacy.createVarFromValDeclaration(value),
      factory.createVar(value),
    )
  }

  def testCreateEquivalentMethodCall(): Unit = {
    val infix = factory.createElement[ScInfixExpr]("a + b")
    samePsi(
      Legacy.createEquivMethodCall(infix),
      factory.createEquivalentMethodCall(infix),
    )
  }

  def testCreateEquivalentQualifiedReference(): Unit = {
    val postfix = factory.createElement[ScPostfixExpr]("xs size")
    samePsi(
      Legacy.createEquivQualifiedReference(postfix),
      factory.createEquivalentQualifiedReference(postfix),
    )
  }

  def testTryCreateElement(): Unit = {
    samePsi(Legacy.createMethodFromText("def f = 1", features), factory.tryCreateElement[ScFunction]("def f = 1").get)
    assertTrue(factory.tryCreateElement[ScFunction]("object O").isEmpty)
  }

  def testCreateAssignReturnsTheToken(): Unit = {
    // The legacy helper returns the enclosing val definition.
    val legacy = Legacy.createAssign.findElementAt("val x ".length)
    samePsi(legacy, factory.createAssign())
    assertEquals("=", legacy.getText)
  }

  def testCreateScalaDocTagName(): Unit = {
    val comment = Legacy.createScalaDocComment("/** @param x description */")
    samePsi(comment.getTags.head.getNameElement, factory.createScalaDocTagName("param"))
  }

  def testCreateScalaDocTagValue(): Unit = {
    val comment = Legacy.createScalaDocComment("/** @param x description */")
    samePsi(comment.getTags.head.getValueElement, factory.createScalaDocTagValue("x"))
  }

  protected lazy val owner = factory.createTypeDefinition("trait Base { def f(x: Int): String; type A; val n: Int }")
  private lazy val members = factory.members
  private val subst = ScSubstitutor.empty
  private lazy val signature = new PhysicalMethodSignature(owner.functions.head, subst)

  def testMethodFromSignature(): Unit =
    samePsi(Legacy.createMethodFromSignature(signature, "???", features), members.methodFromSignature(signature, "???"))

  def testOverrideMethod(): Unit =
    samePsi(Legacy.createOverrideImplementMethod(signature, true, "???", features), members.overrideMethod(signature, true, "???"))

  def testOverrideType(): Unit = {
    implicit val context: Context = Context(place)
    val alias = owner.aliases.head
    samePsi(Legacy.createOverrideImplementType(alias, subst, true, features), members.overrideType(alias, subst, true))
    assertEquals(Legacy.getOverrideImplementTypeSign(alias, subst, true), ScalaMemberFactory.overrideTypeSignature(alias, subst, true))
  }

  def testOverrideVariable(): Unit = {
    val value = owner.members.collectFirst { case v: ScValue => v }.get.declaredElements.head
    samePsi(Legacy.createOverrideImplementVariable(value, subst, true, true, features), members.overrideVariable(value, subst, true, true))
  }

  def testOverrideVariableInClass(): Unit = {
    val value = owner.members.collectFirst { case v: ScValue => v }.get.declaredElements.head
    val legacy = Legacy.createOverrideImplementVariableWithClass(value, subst, true, true, owner, features)
    val actual = members.overrideVariableInClass(value, subst, true, true, owner)
    samePsi(legacy, actual)
    assertSame(owner, actual.syntheticContainingClass)
  }

  def testStandardValue(): Unit = {
    for (text <- Seq("Int", "Boolean", "String", "List[Int]")) {
      val tpe = factory.createType(text).get
      assertEquals(text, Legacy.getStandardValue(tpe), ScalaMemberFactory.standardValue(tpe))
    }
  }

  def testCreateType(): Unit = {
    val legacy = Legacy.createTypeFromText("Int", place, null).get
    val actual = ScalaPsiFactory.inContext(place).createType("Int").get
    assertTrue(legacy.equiv(actual))
  }

  def testCreateImplicitParameterClause(): Unit = {
    for (isClass <- Seq(false, true); isUsing <- Seq(false, true)) {
      val clauses = Seq("x: Int")
      samePsi(
        Legacy.createImplicitClauseFromTextWithContext(clauses, place, isClass, isUsing),
        factory.createImplicitParameterClause(clauses, isClass, isUsing),
      )
    }
  }

  def testCreateTemplateParents(): Unit = {
    val (legacyExtends, legacyParents) = Legacy.createClassTemplateParents("Base[Int]", features)
    val (actualExtends, actualParents) = factory.createTemplateParents("Base[Int]")
    samePsi(legacyExtends, actualExtends)
    samePsi(legacyParents, actualParents)
  }
}

final class ScalaPsiFactoryParityTest_Scala2 extends ScalaPsiFactoryParityTestBase {
  override protected def supportedIn(version: ScalaVersion): Boolean = version == LatestScalaVersions.Scala_2_13
}

class ScalaPsiFactoryParityTest_Scala3 extends ScalaPsiFactoryParityTestBase {
  override protected def supportedIn(version: ScalaVersion): Boolean = version == LatestScalaVersions.Scala_3_3

  def testOverrideExtensionMethods(): Unit = {
    val extension = factory.createElement[ScExtension]("extension (x: Int) { def a: Int = x; def b: Int = 2 }")
    val receiver = ExtensionSignatureInfo(extension, extension.typeParameters, extension.allClauses)
    val signatures = extension.extensionMethods.map { method =>
      new PhysicalMethodSignature(method, ScSubstitutor.empty, extensionSignature = Some(receiver))
    }
    val legacy = signatures.map(Legacy.ExtensionMethodConstructionInfo(_, false, "42"))
    val actual = signatures.map(ScalaPsiFactory.ExtensionMethodConstructionInfo(_, false, "42"))
    samePsi(
      Legacy.createOverrideImplementExtensionMethod(legacy.head, features, false),
      factory.members.overrideExtensionMethod(actual.head, false),
    )
    samePsi(
      Legacy.createOverrideImplementExtensionMethods(legacy, features, true),
      factory.members.overrideExtensionMethods(actual, true),
    )
  }
}
