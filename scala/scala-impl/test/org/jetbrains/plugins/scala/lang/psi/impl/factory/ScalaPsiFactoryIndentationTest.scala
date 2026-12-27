package org.jetbrains.plugins.scala.lang.psi.impl.factory

import com.intellij.psi.PsiElement
import com.intellij.psi.impl.DebugUtil
import com.intellij.psi.impl.source.PsiFileImpl
import com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.plugins.scala.{LatestScalaVersions, ScalaVersion}
import org.jetbrains.plugins.scala.base.ScalaLightCodeInsightFixtureTestCase
import org.jetbrains.plugins.scala.lang.parser.parsing.top.TmplDef
import org.jetbrains.plugins.scala.lang.psi.api.base.literals.ScStringLiteral
import org.jetbrains.plugins.scala.lang.psi.api.expr._
import org.jetbrains.plugins.scala.lang.psi.api.statements._
import org.jetbrains.plugins.scala.lang.psi.api.toplevel.typedef._
import org.jetbrains.plugins.scala.lang.psi.impl.ScalaPsiFactory
import org.jetbrains.plugins.scala.lang.psi.impl.ScalaPsiFactory.TemplateDefKind
import org.jetbrains.plugins.scala.lang.psi.stubs.ScPropertyStub
import org.jetbrains.plugins.scala.lang.psi.types.{ExtensionSignatureInfo, PhysicalMethodSignature, TypePresentationContext}
import org.jetbrains.plugins.scala.lang.psi.types.recursiveUpdate.ScSubstitutor
import org.junit.Assert._

import scala.jdk.CollectionConverters._

class ScalaPsiFactoryIndentationTest extends ScalaLightCodeInsightFixtureTestCase {
  override protected def supportedIn(version: ScalaVersion): Boolean = version == LatestScalaVersions.Scala_3_3

  private lazy val place = configureFromFileText("Owner.scala", "object Owner:\n  val anchor = 1\nend Owner")
  protected lazy val factory = ScalaPsiFactory.inFileContext(place)

  private var previousIndentationSetting = false

  override protected def setUp(): Unit = {
    super.setUp()
    previousIndentationSetting = getScalaCodeStyleSettings.USE_SCALA3_INDENTATION_BASED_SYNTAX
    getScalaCodeStyleSettings.USE_SCALA3_INDENTATION_BASED_SYNTAX = true
  }

  override protected def tearDown(): Unit =
    try getScalaCodeStyleSettings.USE_SCALA3_INDENTATION_BASED_SYNTAX = previousIndentationSetting
    finally super.tearDown()

  private val conditional =
    """if ready then
      |  compute()
      |else
      |  fallback()""".stripMargin
  private val matchType =
    """X match
      |  case String => Int
      |  case _ => Long""".stripMargin
  private val method =
    """def run =
      |  val x = 1
      |  x + 2""".stripMargin

  protected final def assertSameTree(expected: PsiElement, actual: PsiElement): Unit = {
    assertEquals(expected.getClass, actual.getClass)
    assertEquals(expected.getText, actual.getText)
    assertEquals(DebugUtil.psiToString(expected, true), DebugUtil.psiToString(actual, true))
  }

  protected final def checkText(source: String, fragment: PsiElement): Unit = {
    assertEquals(source, fragment.getText)
    assertFalse(s"Parse errors in ${fragment.getText}", PsiTreeUtil.hasErrorElements(fragment))
  }

  def testFileAndTemplatesKeepMembersAfterOutdent(): Unit = {
    val members =
      """
        |  def run =
        |    val x = 1
        |    x + 2
        |  val next = 3""".stripMargin
    val code = s"object Owner:$members\nend Owner"
    val reference = configureScalaFromFileText(code)
    assertFalse(PsiTreeUtil.hasErrorElements(reference))
    val expected = reference.typeDefinitions.head
    val file = factory.createFile(s"$code\nobject Next")
    assertEquals(Seq("Owner", "Next"), file.typeDefinitions.map(_.name).toSeq)
    val templates = Seq(
      file.typeDefinitions.head, factory.createObject(code), factory.createTypeDefinition(code),
      factory.createTemplateDefinition(code), factory.createElement[ScObject](code),
      factory.tryCreateElement[ScObject](code).get, factory.parseElement[ScObject](code)(TmplDef.parse(using _)),
      factory.createTemplateDefinition(TemplateDefKind.Object, "Owner", body = members, needsBlock = true),
    )
    templates.foreach(assertSameTree(expected, _))
  }

  def testMethodAndDefinitionKeepBothStatements(): Unit = {
    val expected = configureScalaFromFileText(method).getFirstChild.asInstanceOf[ScFunctionDefinition]
    checkText(method, expected)
    assertSameTree(expected, factory.createMethod(method))
    assertSameTree(expected, factory.createDefinition(method))
  }

  def testStubRecreatesIndentedPropertyBody(): Unit = {
    val file = configureScalaFromFileText(
      """object Owner:
        |  val result =
        |    val x = 1
        |    x + 2
        |""".stripMargin
    )
    val stubs = file.asInstanceOf[PsiFileImpl].calcStubTree().getPlainList.asScala
    val result = stubs.collectFirst { case s: ScPropertyStub[?] if s.names.contains("result") => s }.get
    val block = result.bodyExpression.get.asInstanceOf[ScBlockExpr]
    assertEquals(result.bodyText.get, block.getText)
    assertEquals(Seq("val x = 1", "x + 2"), block.statements.map(_.getText))
    assertSame(result.getPsi, block.getContext)
  }

  def testStrictCreationRejectsMembersOutsideTheTemplate(): Unit = {
    val detached = ScalaPsiFactory.detached(getProject, factory.features)
    val template = "object Owner:\n  val member = 1"
    checkText(template, detached.createObject(template))
    val outdented = s"$template\nval outside = 2"
    assertFalse(PsiTreeUtil.hasErrorElements(detached.createFile(outdented)))
    assertTrue(detached.ifWellFormed(_.createObject(outdented)).isEmpty)
  }

  def testIndentedExpressionsInEachContext(): Unit = {
    val source = s"val result = $conditional"
    val original = configureScalaFromFileText(source).getFirstChild.asInstanceOf[ScPatternDefinition].expr.get
    checkText(conditional, original)
    for (f <- Seq(factory, ScalaPsiFactory.detached(getProject, factory.features),
      ScalaPsiFactory.inContext(original.getContext), ScalaPsiFactory.inPlaceOf(original))) {
      assertSameTree(original, f.createExpression(conditional))
      assertSameTree(original, f.tryCreateExpression(conditional).get)
    }
  }

  def testMatchTypesAndAliases(): Unit = {
    val alias = s"type Select[X] = $matchType"
    val expected = configureScalaFromFileText(alias).getFirstChild.asInstanceOf[ScTypeAliasDefinition]
    checkText(alias, expected)
    assertSameTree(expected, factory.createTypeAlias(alias))
    assertSameTree(expected, factory.createTypeAliasDefinition(alias))
    val expectedType = expected.aliasedTypeElement.get
    assertSameTree(expectedType, factory.createTypeElement(matchType))
    assertSameTree(expectedType, factory.tryCreateTypeElement(matchType).get)
    assertTrue(factory.createType(matchType.replace("X match", "String match")).isDefined)
    val declaration = s"def choose[X]: $matchType"
    checkText(declaration, factory.createDeclaration(declaration))
  }

  def testDefaultArgumentsAndParameterClauses(): Unit = {
    val param = s"x: Int = $conditional"
    val clause = s"(\n  $param\n)"
    checkText(param, factory.createParameter(param))
    checkText(param, factory.createClassParameter(param))
    checkText(clause, factory.createParameterClause(clause))
    checkText(clause, factory.createClassParameterClause(clause))
    checkText(clause, factory.createParameterClauses(clause))
    checkText(clause, factory.createClassParameterClauses(clause))
  }

  def testMatchTypesInParameterAndTypeParameterPositions(): Unit = {
    val param = s"x: $matchType"
    checkText(param, factory.createLambdaParameter(param))
    checkText(s"($param)", factory.createLambdaParameterClause(s"($param)"))
    checkText(matchType, factory.createParameterType(matchType))
    checkText(s"(using $param)", factory.createImplicitParameterClause(Seq(param), isClassParameter = false, isUsing = true))
    val bound = s"A <: $matchType"
    checkText(bound, factory.createTypeParameter(bound))
    checkText(s"[$bound]", factory.createTypeParameterClause(s"[$bound]"))
    val evidence = s"Show[\n  $matchType\n]"
    checkText(evidence, factory.createContextBound(evidence))
    checkText("List[\n  t\n]", factory.createPatternType("List[\n  t\n]"))
  }

  def testPatternsAnnotationsAndInvocations(): Unit = {
    val pattern = "Some(\n  (a, b)\n)"
    checkText(pattern, factory.createPattern(pattern))
    val args = s"(\n$conditional\n)"
    checkText(s"@Ann$args", factory.createAnnotation(s"Ann$args"))
    checkText(s"Base$args", factory.createConstructorInvocation(s"Base$args"))
    checkText(s"this$args", factory.createSelfInvocation(s"this$args"))
    checkText(s"Base$args", factory.createTemplateParents(s"Base$args")._2)
  }

  def testMultilineImportsAndReferences(): Unit = {
    val selectors = "pkg.{\n  First,\n  Second as Alias\n}"
    checkText(s"import $selectors", factory.createImport(s"import $selectors"))
    checkText(selectors, factory.createImportExpression(selectors, escapeKeywords = false))
    val path = "root\n  .member"
    checkText(path, factory.createReferenceExpression(path))
    checkText(path, factory.createStableReference(path))
  }

  def testNestedMatchAndBracelessBlock(): Unit = {
    val clauses = Seq("case true =>\n  val x = 1\n  x", "case false =>\n  0")
    val matched = factory.createMatch("ready", clauses)
    assertEquals(clauses, matched.clauses.map(_.getText))
    assertFalse(PsiTreeUtil.hasErrorElements(matched))
    val statements = s"val x = $conditional\nx + 1"
    val block = factory.createBlockWithoutBraces(statements)
    checkText(statements, block)
    assertEquals(Seq(s"val x = $conditional", "x + 1"), block.statements.map(_.getText))
  }

  def testMatchOnAnIndentedConditional(): Unit = {
    val matched = factory.createMatch(conditional, Seq("case x => x"))
    val scrutinee = matched.expression.get match {
      case ScParenthesisedExpr(inner) => inner
      case other => other
    }
    checkText(conditional, scrutinee)
    assertEquals(Seq("case x => x"), matched.clauses.map(_.getText))
    assertFalse(matched.getText, PsiTreeUtil.hasErrorElements(matched))
  }

  def testBracedBlocksKeepIndentedExpressions(): Unit = {
    val expr = factory.createExpression(conditional)
    val one = factory.createBlock(expr)
    val many = factory.createBlock(Seq(expr, factory.createExpression("done")))
    val braced = factory.createBracedBlock(expr).asInstanceOf[ScBlockExpr]
    Seq(one, many, braced).foreach { block =>
      assertFalse(PsiTreeUtil.hasErrorElements(block))
      checkText(conditional, block.exprs.head)
    }
    assertEquals(Seq(conditional, "done"), many.exprs.map(_.getText))
    val lambda = factory.createElement[ScFunctionExpr]("x =>\n  val y = x + 1\n  y")
    val block = factory.createLambdaBlock(lambda).asInstanceOf[ScBlockExpr]
    assertFalse(PsiTreeUtil.hasErrorElements(block))
    val Seq(function: ScFunctionExpr) = block.statements: @unchecked
    assertEquals(Seq("val y = x + 1", "y"), function.result.get.asInstanceOf[ScBlock].statements.map(_.getText))
  }

  def testBracedBlockKeepsLocalDefinitionAndResult(): Unit = {
    for ((definition, result) <- Seq("val x = 1" -> "x + 2", "val (x, y) = (1, 2)" -> "x + y")) {
      val source = s"def run =\n  $definition\n  $result"
      val function = configureScalaFromFileText(source).getFirstChild.asInstanceOf[ScFunctionDefinition]
      val body = function.body.get.asInstanceOf[ScBlockExpr]
      val block = factory.createBlock(body.statements)

      checkText(s"{\n$definition\n$result\n}", block)
      assertEquals(Seq(definition, result), block.statements.map(_.getText))
    }
  }

  def testValuesVariablesAndForBindings(): Unit = {
    val expr = factory.createExpression(conditional)
    val value = factory.createValueOrVariable("x", Some("Int"), false, Some(expr)).asInstanceOf[ScValue]
    checkText(s"val x: Int = $conditional", value)
    checkText(s"var x: Int = $conditional", factory.createVar(value))
    val variable = factory.createValueOrVariable("x", "Int", true, expr).asInstanceOf[ScVariable]
    checkText(s"val x: Int = $conditional", factory.createVal(variable))
    implicit val tpc: TypePresentationContext = TypePresentationContext(place)
    val typed = factory.createValueOrVariable(factory.createType("Int").get, "x", false, conditional)
    checkText(conditional, typed.asInstanceOf[ScPatternDefinition].expr.get)
    checkText(s"val x: Int = $conditional", factory.createPatternDefinition("x", "Int", expr))
    val param = factory.createClassParameter(s"var x: Int = $conditional")
    checkText(s"val x: Int = $conditional", factory.createVal(param))
    checkText(s"x: Int = $conditional", factory.createForBinding("x", expr, "Int"))
  }

  def testForBindingWithMultipleStatementsInThenBranch(): Unit = {
    val source =
      """for
        |  x <- xs
        |  y = if ready then
        |    val tmp = f(x)
        |    g(tmp)
        |  else h(x)
        |yield y""".stripMargin
    val loop = configureScalaFromFileText(source).getFirstChild.asInstanceOf[ScFor]
    assertFalse(source, PsiTreeUtil.hasErrorElements(loop))
    val expected = loop.enumerators.get.forBindings.head
    val rhs = factory.createExpression("if ready then\n  val tmp = f(x)\n  g(tmp)\nelse h(x)")
    val actual = factory.createForBinding("y", rhs, "")
    checkText(s"y = ${rhs.getText}", actual)
    val result = actual.expr.get.asInstanceOf[ScIf]
    assertEquals(expected.expr.get.asInstanceOf[ScIf].thenExpression.get.asInstanceOf[ScBlock].statements.map(_.getText),
      result.thenExpression.get.asInstanceOf[ScBlock].statements.map(_.getText))
  }

  def testValueWithBracelessBlockInitializer(): Unit = {
    val block = factory.createBlockWithoutBraces("val tmp = compute()\ntmp + 1")
    val value = factory.createPatternDefinition("result", "Int", block)
    assertFalse(value.getText, PsiTreeUtil.hasErrorElements(value))
    val rhs = value.expr.get.asInstanceOf[ScBlock]
    assertEquals(block.statements.map(_.getText), rhs.statements.map(_.getText))
  }

  def testTemplateBodiesKeepNestedMethodAndFollowingMember(): Unit = {
    val members = s"$method\nval next = 3"
    for (isGiven <- Seq(false, true)) {
      val body = factory.createTemplateBodyWithMember(members, isGiven)
      assertFalse(body.getText, PsiTreeUtil.hasErrorElements(body))
      assertEquals(body.getText, 2, body.members.size)
      assertEquals("val next = 3", body.members.last.getText)
      val result = body.functions.head.asInstanceOf[ScFunctionDefinition].body.get.asInstanceOf[ScBlock]
      assertEquals(Seq("val x = 1", "x + 2"), result.statements.map(_.getText))
    }
  }

  def testGeneratedMethodsKeepTheWholeIndentedBody(): Unit = {
    val base = configureScalaFromFileText("trait Base:\n  def compute(): Int").typeDefinitions.head
    val signature = new PhysicalMethodSignature(base.functions.head, ScSubstitutor.empty)
    val methods = Seq(factory.members.methodFromSignature(signature, conditional),
      factory.members.overrideMethod(signature, needsOverrideModifier = true, conditional))
    methods.foreach { method =>
      val body = method.asInstanceOf[ScFunctionDefinition].body.get
      assertFalse(method.getText, PsiTreeUtil.hasErrorElements(method))
      assertTrue(body.getText, body.isInstanceOf[ScIf])
      assertTrue(body.getText, body.asInstanceOf[ScIf].elseExpression.isDefined)
    }
  }

  def testGeneratedExtensionMethodsKeepBodiesAndSiblings(): Unit = {
    val text =
      """extension (x: Int)
        |  /** First method. */
        |  def a: Int = x
        |  def b: Int = x""".stripMargin
    val ext = configureScalaFromFileText(text).getFirstChild.asInstanceOf[ScExtension]
    val receiver = ExtensionSignatureInfo(ext, ext.typeParameters, ext.allClauses)
    val infos = ext.extensionMethods.map { method =>
      val signature = new PhysicalMethodSignature(method, ScSubstitutor.empty, extensionSignature = Some(receiver))
      ScalaPsiFactory.ExtensionMethodConstructionInfo(signature, false, conditional)
    }
    val single = factory.members.overrideExtensionMethod(infos.head, wrapMultipleExtensionsWithBraces = false)
    val multiple = Seq(false, true).map(factory.members.overrideExtensionMethods(infos, _))
    assertEquals(Seq("a"), single.extensionMethods.map(_.name))
    assertEquals("/** First method. */", single.extensionMethods.head.docComment.get.getText)
    multiple.foreach(ext => assertEquals(Seq("a", "b"), ext.extensionMethods.map(_.name)))
    for (extension <- single +: multiple; method <- extension.extensionMethods) {
      assertFalse(extension.getText, PsiTreeUtil.hasErrorElements(extension))
      val body = method.asInstanceOf[ScFunctionDefinition].body.get.asInstanceOf[ScIf]
      assertTrue(body.getText, body.elseExpression.isDefined)
    }
  }

  def testInfixCallWithColonArgument(): Unit = {
    val code = "val result = xs map:\n  x =>\n    val y = x + 1\n    y"
    val original = configureScalaFromFileText(code).getFirstChild.asInstanceOf[ScPatternDefinition].expr.get
    assertFalse(code, PsiTreeUtil.hasErrorElements(original))
    val call = factory.createEquivalentMethodCall(original.asInstanceOf[ScInfixExpr])
    assertEquals("xs.map", call.getInvokedExpr.getText)
    assertEquals(1, call.argumentExpressions.size)
    checkText("x =>\n    val y = x + 1\n    y", call.argumentExpressions.head)
    assertFalse(call.getText, PsiTreeUtil.hasErrorElements(call))
  }

  def testInfixCallWithMultipleStatementsInColonArgument(): Unit = {
    val code = "val result = xs append:\n  val tmp = compute()\n  tmp + 1"
    val original = configureScalaFromFileText(code).getFirstChild.asInstanceOf[ScPatternDefinition].expr.get
    checkText(code.stripPrefix("val result = "), original)
    val call = factory.createEquivalentMethodCall(original.asInstanceOf[ScInfixExpr])
    assertEquals("xs.append", call.getInvokedExpr.getText)
    assertEquals(1, call.argumentExpressions.size)
    val block = call.argumentExpressions.head.asInstanceOf[ScBlock]
    assertEquals(Seq("val tmp = compute()", "tmp + 1"), block.statements.map(_.getText))
    assertFalse(call.getText, PsiTreeUtil.hasErrorElements(call))
  }

  def testPostfixReferenceWithMultilineOperand(): Unit = {
    val operand = s"($conditional)"
    val code = s"val result = $operand size"
    val original = configureScalaFromFileText(code).getFirstChild.asInstanceOf[ScPatternDefinition].expr.get
    assertFalse(code, PsiTreeUtil.hasErrorElements(original))
    val ref = factory.createEquivalentQualifiedReference(original.asInstanceOf[ScPostfixExpr])
    checkText(s"$operand.size", ref)
  }

  def testInfixCallWithIndentedCaseClauses(): Unit = {
    val code = "xs collect:\n  case Some(x) => x\n  case None => 0"
    val infix = configureScalaFromFileText(code).getFirstChild.asInstanceOf[ScInfixExpr]
    checkText(code, infix)
    val call = factory.createEquivalentMethodCall(infix)
    val block = call.argumentExpressions.head.asInstanceOf[ScBlockExpr]
    assertEquals(Seq("case Some(x) => x", "case None => 0"), block.caseClauses.get.caseClauses.map(_.getText.trim))
    assertFalse(call.getText, PsiTreeUtil.hasErrorElements(call))
  }

  def testMultilineLiteralKeepsItsValueInsideTemplateBodies(): Unit = {
    val value = "first\nsecond\n  third"
    val text = "\"\"\"" + value + "\"\"\""
    assertEquals(value, factory.createStringLiteral(text).getValue)
    for (isGiven <- Seq(false, true)) {
      val body = factory.createTemplateBodyWithMember(s"val s = $text", isGiven)
      val literal = body.members.head.asInstanceOf[ScPatternDefinition].expr.get.asInstanceOf[ScStringLiteral]
      assertEquals(value, literal.getValue)
    }
  }

  def testEmptyTemplateDefinitionsWithEndMarkers(): Unit = {
    for (kind <- Seq(TemplateDefKind.Class, TemplateDefKind.Trait, TemplateDefKind.Object, TemplateDefKind.Given)) {
      val definition = factory.createTemplateDefinition(kind, "T", needsBlock = true)
      assertFalse(definition.getText, PsiTreeUtil.hasErrorElements(definition))
      assertTrue(definition.getText, definition.extendsBlock.templateBody.exists(_.members.isEmpty))
    }
  }

  def testEmptyTemplateBodiesCanAcceptAMember(): Unit = {
    for (isGiven <- Seq(false, true)) {
      val body = factory.createTemplateBody(isGiven)
      assertNotNull(body)
      assertTrue(body.members.isEmpty)
      val header = if (isGiven) "given T with" else "class T"
      val source = s"$header${body.getText}\n  val added = 1"
      val filled = configureScalaFromFileText(source).getFirstChild.asInstanceOf[ScTemplateDefinition]
      checkText(source, filled)
      assertEquals(Seq("val added = 1"), filled.extendsBlock.templateBody.get.members.map(_.getText))
    }
  }
}

final class ScalaPsiFactoryIndentationTest_Scala3_10 extends ScalaPsiFactoryIndentationTest {
  override protected def supportedIn(version: ScalaVersion): Boolean = version == LatestScalaVersions.Scala_3_10

  def testConditionalGivenWithColonBody(): Unit = {
    val source =
      """given [A] => Ord[A] => Ord[List[A]]:
        |  def compare(xs: List[A], ys: List[A]): Int =
        |    val sizes = (xs.size, ys.size)
        |    sizes._1 - sizes._2""".stripMargin
    val expected = configureScalaFromFileText(source).typeDefinitions.head
    checkText(source, expected)
    assertSameTree(expected, factory.createTemplateDefinition(source))
  }
}
