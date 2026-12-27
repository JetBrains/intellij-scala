package org.jetbrains.plugins.scala.lang.psi.impl

import com.intellij.lang.{ASTNode, LanguageParserDefinitions, PsiBuilderFactory}
import com.intellij.openapi.diagnostic.ControlFlowException
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.text.StringUtil.convertLineSeparators
import com.intellij.psi._
import com.intellij.psi.impl.source.codeStyle.CodeEditUtil
import com.intellij.psi.impl.source.tree.TreeElement
import com.intellij.psi.tree.IElementType
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.LightVirtualFile
import com.intellij.util.IncorrectOperationException
import org.apache.commons.lang3.StringUtils
import org.jetbrains.annotations.{NonNls, Nullable}
import org.jetbrains.plugins.scala.{Scala3Language, ScalaLanguage}
import org.jetbrains.plugins.scala.extensions._
import org.jetbrains.plugins.scala.lang.lexer.{ScalaKeywordTokenType, ScalaLexer, ScalaTokenType, ScalaTokenTypes}
import org.jetbrains.plugins.scala.lang.parser.ScalaElementType
import org.jetbrains.plugins.scala.lang.parser.parsing.{CompilationUnit, base, expressions, params, statements, top, types}
import org.jetbrains.plugins.scala.lang.parser.parsing.builder.{ScalaPsiBuilder, ScalaPsiBuilderFactory}
import org.jetbrains.plugins.scala.lang.psi.api.{ScalaFile, ScalaPsiElement}
import org.jetbrains.plugins.scala.lang.psi.api.base._
import org.jetbrains.plugins.scala.lang.psi.api.base.literals.ScStringLiteral
import org.jetbrains.plugins.scala.lang.psi.api.base.patterns._
import org.jetbrains.plugins.scala.lang.psi.api.base.types._
import org.jetbrains.plugins.scala.lang.psi.api.expr._
import org.jetbrains.plugins.scala.lang.psi.api.expr.xml._
import org.jetbrains.plugins.scala.lang.psi.api.statements._
import org.jetbrains.plugins.scala.lang.psi.api.statements.params._
import org.jetbrains.plugins.scala.lang.psi.api.toplevel.imports.{ScImportExpr, ScImportStmt}
import org.jetbrains.plugins.scala.lang.psi.api.toplevel.templates.{ScTemplateBody, ScTemplateParents}
import org.jetbrains.plugins.scala.lang.psi.api.toplevel.typedef._
import org.jetbrains.plugins.scala.lang.psi.impl.expr.ScBlockImpl
import org.jetbrains.plugins.scala.lang.psi.types._
import org.jetbrains.plugins.scala.lang.psi.types.result._
import org.jetbrains.plugins.scala.lang.scaladoc.psi.api._
import org.jetbrains.plugins.scala.project.{ProjectContext, ProjectExt, ScalaFeatures, ScalaFeaturesProvider}
import org.jetbrains.plugins.scalaDirective.psi.api.ScDirective

import scala.annotation.tailrec
import scala.reflect.{ClassTag, classTag}

/**
 * Creates synthetic PSI using the chosen language features. A factory can retain source PSI for the
 * duration of one operation.
 *
 * Physical parents and containing files are always those of the synthetic syntax tree. `fragmentContext`
 * overrides the returned fragment's semantic parent (`getContext`). `fileContext` connects its containing
 * synthetic file to an external environment. A `representedElement` additionally supplies the fragment's
 * contextual identity (for example, which argument or lambda body it represents), siblings and relative offset.
 * The caller controls insertion and replacement in the original tree.
 */
final class ScalaPsiFactory private (
  val project: Project,
  val features: ScalaFeatures,
  private val fileContext: Option[PsiElement],
  private val fragmentContext: Option[PsiElement],
  private val representedElement: Option[PsiElement],
  val psiEventsEnabled: Boolean = false,
  private val strict: Boolean = false,
) {
  import ScalaPsiFactory._
  import org.jetbrains.plugins.scala.lang.lexer.ScalaTokenTypes._
  import org.jetbrains.plugins.scala.lang.psi.ScalaPsiUtil._
  import org.jetbrains.plugins.scala.lang.refactoring.util.ScalaNamesUtil._

  @inline
  private implicit def projectContext: ProjectContext = project

  /** The PSI relationships of a factory never change; only its configuration does. */
  @inline
  private def copy(
    features: ScalaFeatures = this.features,
    psiEventsEnabled: Boolean = this.psiEventsEnabled,
    strict: Boolean = this.strict,
  ): ScalaPsiFactory =
    new ScalaPsiFactory(project, features, fileContext, fragmentContext, representedElement, psiEventsEnabled, strict)

  /** Changes the language configuration without changing any PSI relationships. */
  def withFeatures(features: ScalaFeatures): ScalaPsiFactory =
    copy(features = languageFeatures(features))

  /** Enables IntelliJ PSI change notifications for the in-memory files backing all generated PSI.
   * Use the event-enabled factory under write access.
   */
  def withPsiEvents(enabled: Boolean = true): ScalaPsiFactory =
    if (enabled == psiEventsEnabled) this
    else copy(psiEventsEnabled = enabled)

  /**
   * Runs `create` with a copy of this factory that rejects incomplete code, and returns `None` when
   * creation fails. By default, the `create*` methods accept incomplete code and retain its error elements.
   * Inside `create`, an element parsed from a text must be free of error elements and span that whole text:
   * {{{
   *   factory.ifWellFormed(_.createExpression(text)) // None for "foo(1, " and for "1; 2"
   * }}}
   * To only turn a creation failure into `None`, without rejecting error elements, use [[ScalaPsiFactory.attempt]].
   */
  def ifWellFormed[E](create: ScalaPsiFactory => E): Option[E] =
    attempt(create(withStrictness(true)))

  private def withStrictness(strict: Boolean): ScalaPsiFactory =
    if (strict == this.strict) this
    else copy(strict = strict)

  /** Parses a whole file, preserving surrounding whitespace and normalizing line separators. */
  def createFile(text: String): ScalaFile =
    parseSyntheticFile(text)(CompilationUnit()(using _))(identity)

  /**
   * Like the other `create*` methods, this accepts incomplete code. That includes text that is not balanced,
   * such as an unterminated string or an unclosed bracket: the created expression then extends past the given
   * text. With `exact`, the creation fails unless the expression has exactly the given text.
   */
  def createExpression(text: String, exact: Boolean = false): ScExpression =
    created[ScExpression](text)(parseExpression(convertLineSeparators(text), exact))

  def tryCreateExpression(text: String, exact: Boolean = true): Option[ScExpression] = attempt(createExpression(text, exact))

  def createTypeElement(text: String, isPattern: Boolean = false, typeVariables: Boolean = false): ScTypeElement =
    parse[ScTypeElement](text)(types.ParamType.parseWithoutScParamTypeCreation(isPattern, typeVariables)(using _))

  def tryCreateTypeElement(text: String): Option[ScTypeElement] = attempt(createTypeElement(text))

  def createMethod(text: String): ScFunction =
    created[ScFunction](text)(parseTopLevelElement[ScFunction](text))

  def createDefinition(text: String): ScMember = parse[ScMember](text)(statements.Def.parse(using _))

  def createDeclaration(text: String): ScDeclaration = parse[ScDeclaration](text)(statements.Dcl.parse(using _))

  def createTypeAlias(text: String): ScTypeAlias = created[ScTypeAlias](text)(parseMember(text))

  def createTemplateDefinition(text: String): ScTemplateDefinition =
    parse[ScTemplateDefinition](text)(top.TmplDef.parse(using _))

  def createTypeDefinition(text: String): ScTypeDefinition =
    parse[ScTypeDefinition](text)(top.TmplDef.parse(using _))

  def createTypeAliasDefinition(text: String): ScTypeAliasDefinition =
    parse[ScTypeAliasDefinition](text)(statements.Def.parse(using _))

  def createPatternType(text: String): ScTypeElement =
    parse[ScTypeElement](text)(types.Type(isPattern = true)(using _))

  def createObject(text: String): ScObject = parse[ScObject](text)(top.TmplDef.parse(using _))

  def createImport(text: String): ScImportStmt = parse[ScImportStmt](text)(base.Import.parse(using _))

  def createImportExpression(text: String, escapeKeywords: Boolean = true): ScImportExpr = {
    val source = if (escapeKeywords) escapeKeywordsFqn(text) else text
    created[ScImportExpr](source)(parseTopLevelElement[ScImportStmt](s"import $source").importExprs.headOption.orNull)
  }

  def createReferenceExpression(text: String): ScReferenceExpression =
    created[ScReferenceExpression](text)(parseExpression(convertLineSeparators(text), exact = true))

  def createStableReference(text: String, escapeKeywords: Boolean = false): ScStableCodeReference =
    parse[ScStableCodeReference](if (escapeKeywords) escapeKeywordsFqn(text) else text) {
      types.StableId(ScalaElementType.REFERENCE)(using _)
    }

  def createPattern(text: String): ScPattern =
    created[ScPattern](text) {
      val matchStatement = parseTopLevelElement[ScMatch](s"x match { case $text => }")
      matchStatement.clauses.head.pattern.get
    }

  def createParameter(text: String): ScParameter =
    created[ScParameter](text) {
      val function = parseTopLevelElement[ScFunction](s"def foo($text) = null")
      function.parameters.head
    }

  def createClassParameter(text: String): ScClassParameter =
    created[ScClassParameter](text) {
      createFile(s"class a($text)").typeDefinitions.head.asInstanceOf[ScClass]
        .constructor.get.parameters.head
    }

  def createLambdaParameter(text: String): ScParameter =
    created[ScParameter](text) {
      parseTopLevelElement[ScFunctionExpr](s"($text) => ()").parameters.headOption.orNull
    }

  def createParameterClause(text: String = "()"): ScParameterClause =
    created[ScParameterClause](text) {
      val function = parseTopLevelElement[ScFunction](s"def foo$text = null")
      function.paramClauses.clauses.head
    }

  def createParameterClauses(text: String): ScParameters =
    parse[ScParameters](text)(params.ParamClauses()(using _))

  def createClassParameterClauses(text: String): ScParameters =
    parse[ScParameters](text)(top.params.ClassParamClauses.parse(using _))

  def createTypeParameter(text: String): ScTypeParam =
    created[ScTypeParam](text) {
      val function = parseTopLevelElement[ScFunction](s"def foo[$text]() = {}")
      function.typeParameters.head
    }

  def createTypeParameterClause(text: String): ScTypeParamClause =
    parse[ScTypeParamClause](text)(params.TypeParamClause.parse(using _))

  def createContextBound(text: String): ScContextBound =
    parse[ScContextBound](text)(types.ContextBound()(using _))

  def createParameterType(text: String): ScParameterType =
    created[ScParameterType](text)(parseTopLevelElement[ScFunctionExpr](s"(_: $text) => ()").parameters.head.paramType.get)

  def createAnnotation(text: String): ScAnnotation = {
    val annotationText = "@" + text.stripPrefix("@")
    created[ScAnnotation](annotationText) {
      parseTopLevelElement[PsiElement](s"$annotationText\ndef foo").getFirstChild.getFirstChild
    }
  }

  def createConstructorInvocation(text: String): ScConstructorInvocation =
    parse[ScConstructorInvocation](text) { implicit builder =>
      import org.jetbrains.plugins.scala.lang.parser.ScalaPsiBuilderExt
      builder.withDisabledNewlines { base.Constructor() }
    }

  def createSelfInvocation(text: String): ScSelfInvocation =
    parse[ScSelfInvocation](text) { implicit builder =>
      import org.jetbrains.plugins.scala.lang.parser.ScalaPsiBuilderExt
      builder.withDisabledNewlines { expressions.SelfInvocation() }
    }

  /** Renders a template using the project's braces/indentation settings and this factory's features. */
  def createTemplateDefinition(
    kind: TemplateDefKind,
    name: String = "td",
    body: String = "",
    needsBlock: Boolean = false,
    forceBraces: Boolean = false,
  ): ScTemplateDefinition = {
    createTemplateDefinition(templateDefinitionText(kind, name, body, needsBlock, forceBraces))
  }

  def createStringLiteral(text: String): ScStringLiteral =
    created[ScStringLiteral](text)(parseExpression(convertLineSeparators(text), exact = true))

  def createBlockWithoutBraces(text: String): ScBlock =
    created[ScBlock](text) {
      parseSyntheticFile(text.trim)(expressions.Block.Braceless(stopOnOutdent = false, needNode = true)(using _))(
        _.getFirstChild match {
          case b: ScBlockImpl => b
          case _             => null
        }
      )
    }

  def createValueOrVariable(name: String, typeText: Option[String], isVariable: Boolean, body: Option[ScExpression]): ScValueOrVariable =
    createValueOrVariable(name, typeText.orNull, isVariable, body.orNull)

  def createTemplateBody(isGiven: Boolean = false): ScTemplateBody =
    createTemplateBodyWithMember("", isGiven)

  def createIdentifier(name: String): ASTNode = {
    try {
      createFile(s"package ${escapeKeyword(name)}".trim).getNode
        .getLastChildNode.getLastChildNode.getLastChildNode
    }
    catch {
      case c: ControlFlowException => throw c
      case throwable: Throwable => throw ScalaPsiElementCreationException("identifier", name, cause = throwable)
    }
  }

  def createModifier(text: String): PsiElement =
    parseTopLevelElement[ScClass](s"$text class a").getModifierList.getFirstChild

  def createWhitespace(text: String = " "): PsiElement = parseExpression(s"1$text+ 1", exact = true).findElementAt(1)

  def createNewLine(text: String = "\n"): PsiElement =
    createFile(text).getFirstChild

  def createComment(text: String): PsiComment = {
    val definition = parseTopLevelElement[ScClass](s"$text\nclass a")
    definition.allComments.headOption.getOrElse {
      throw ScalaPsiElementCreationException("scala comment", text)
    }
  }

  def createScalaDocComment(text: String): ScDocComment = attach(parseDocComment(text))

  def createDirectiveValue(text: String): PsiElement = {
    val directiveText = s"//> using key $text"
    parseTopLevelElement[ScDirective](directiveText)
      .value
      .getOrElse(throw ScalaPsiElementCreationException("directive value", text))
  }

  def createWildcardNode(): ASTNode = {
    val wildcard = if (features.isScala3) "*" else "_"
    createFile(s"import a.$wildcard").getLastChild.getLastChild.getLastChild.getNode
  }

  /** Parses a top-level element. Error PSI is retained for editor operations on incomplete code. */
  def createElement[E <: PsiElement: ClassTag](text: String): E = {
    createFile(text.trim).getFirstChild match {
      case element: E if isAccepted(element, text) => attachIfScala(element)
      case _ => throw ScalaPsiElementCreationException(classTag[E].runtimeClass.getSimpleName, text)
    }
  }

  def tryCreateElement[E <: PsiElement: ClassTag](text: String): Option[E] = attempt(createElement[E](text))

  def createType(text: String): Option[ScType] =
    tryCreateTypeElement(text).map(_.`type`().getOrAny) // FIXME this should probably be a None instead of Some(Any)

  def createClassParameterClause(text: String = "()"): ScParameterClause =
    created[ScParameterClause](text) {
      parseTopLevelElement[ScClass](s"class C$text").constructor.get.parameterList.clauses.head
    }

  def createImplicitParameterClause(clauses: Iterable[String], isClassParameter: Boolean, isUsing: Boolean): ScParameterClause = {
    if (clauses.isEmpty) throw new IncorrectOperationException("At least one clause required.")
    val keyword = if (features.isScala3 && isUsing) "using" else "implicit"
    val text = s"($keyword ${clauses.mkString(", ")})"
    if (isClassParameter) createClassParameterClause(text) else createParameterClause(text)
  }

  def createDocReference(text: String): ScStableCodeReference =
    parse[ScDocResolvableCodeReference](text)(types.StableId(ScalaElementType.DOC_REFERENCE)(using _))

  def createEmptyModifierList(): ScModifierList =
    parse[ScModifierList]("") { _.mark().done(ScalaElementType.MODIFIERS) }

  def createLambdaParameterClause(@NonNls clauseText: String): ScParameterClause =
    attach {
      val functionExpression = parseTopLevelElement[ScFunctionExpr](s"$clauseText => null")
      functionExpression.params.clauses.head
    }

  def createMatch(@NonNls element: String, caseClauses: Seq[String]): ScMatch =
    attach {
      val clausesText = caseClauses.mkString("{ ", "\n", " }")
      parseTopLevelElement[PsiElement](s"$element match $clausesText") match {
        case matched: ScMatch if matched.expression.exists(_.textMatches(element.trim)) => matched
        // Without parentheses `match` can bind to the last branch of an `if`.
        case _ => parseTopLevelElement[ScMatch](s"($element\n) match $clausesText")
      }
    }

  def createBlock(expression: PsiElement): ScBlockExpr =
    createBlock(Seq(expression))

  def createBlock[CC[+X] <: collection.Seq[X]](expressions: CC[PsiElement]): ScBlockExpr =
    attach {
      val text = Iterator.fill(expressions.size)("placeholder").mkString("{\n", "\n", "\n}")
      val block = parseTopLevelElement[ScBlockExpr](text)
      block.exprs.zip(expressions).foreach { case (placeholder, element) =>
        placeholder.replace(element)
      }
      block
    }

  def createValueOrVariable(
    `type`: ScType,
    name: String,
    isVariable: Boolean,
    @Nullable exprText: String,
    isPresentableText: Boolean = false,
  )(implicit tpc: TypePresentationContext): ScValueOrVariable = {
    val typeText = `type` match {
      case null                    => ""
      case tp if isPresentableText => tp.presentableText
      case tp                      => tp.canonicalText(tpc)
    }
    val expr = Option(exprText).map(parseExpression(_, exact = true))
    createValueOrVariable(name, typeText, isVariable, expr.orNull)
  }

  def createValueOrVariable(name: String, typeName: String, isVariable: Boolean, @Nullable body: ScExpression): ScValueOrVariable =
    attach(parseValueMember(name, typeName, body, isVariable = isVariable).asInstanceOf[ScValueOrVariable])

  def createVal(parameter: ScClassParameter): ScClassParameter =
    attach {
      val clauseText = replaceKeywordTokenIn(parameter).parenthesize()
      createFile(s"class a$clauseText").typeDefinitions.head
        .asInstanceOf[ScClass].constructor.get.parameters.head
    }

  def createVal(variable: ScVariable): ScValue =
    attach(parseWithReplacedKeyword(variable, kVAR, kVAL).asInstanceOf[ScValue])

  def createVar(value: ScValue): ScVariable =
    attach(parseWithReplacedKeyword(value, kVAL, kVAR).asInstanceOf[ScVariable])

  def createForBinding(name: String, expr: ScExpression, typeName: String): ScForBinding =
    attach {
      val typeText = Option(typeName).collect { case name if name.nonEmpty => s": $name" }.getOrElse("")

      val enumText = s"$name$typeText = ${expr.getText}"
      // Start the binding at column zero so the wrapper preserves the RHS's relative indentation.
      val text = s"for {\ni <- 1 to 239\n$enumText\n} yield ()"
      val forStmt = parseTopLevelElement[ScFor](text)

      forStmt.enumerators.flatMap {
        _.forBindings.headOption
      }.getOrElse {
        throw ScalaPsiElementCreationException("enumerator", enumText)
      }
    }

  def createNewLineNode(@NonNls text: String = "\n"): ASTNode =
    createNewLine(text).getNode

  def createBracedBlock(expression: ScExpression): ScExpression =
    attach {
      val definition = s"val b = {\n${expression.getText}\n}"
      parseValueExpression(definition)
    }

  def createLambdaBlock(expression: ScFunctionExpr): ScExpression =
    attach {
      val params = expression.params.getText
      val body = expression.result.map(_.getText).getOrElse("")
      val definition = s"val b = {$params=>\n$body\n}"
      parseValueExpression(definition)
    }

  def createPatternDefinition(
    name: String,
    typeName: String,
    body: ScExpression,
    modifiers: String = "",
    isVariable: Boolean = false,
  ): ScPatternDefinition =
    attach(parseValueMember(name, typeName, body, modifiers, isVariable).asInstanceOf[ScPatternDefinition])

  def createTemplateBodyWithMember(memberText: String, isGiven: Boolean): ScTemplateBody =
    attach {
      val kind = if (isGiven) TemplateDefKind.Given else TemplateDefKind.Class
      val definition = parseTemplateWithBody(kind, memberText, forceBraces = false)
      definition.extendsBlock.templateBody.getOrElse(throw ScalaPsiElementCreationException("template body", memberText))
    }

  def createTemplateParents(@NonNls superName: String): (PsiElement, ScTemplateParents) = {
    val text =
      s"""class a extends $superName {
         |}""".stripMargin

    val extendsBlock = parseTopLevelElement[ScClass](text).extendsBlock
    (extendsBlock.findFirstChildByType(kEXTENDS).get, attach(extendsBlock.templateParents.get))
  }

  def createSemicolon(): PsiElement =
    parseTopLevelElement(";")

  def createColon(): PsiElement =
    parseTopLevelElement[ScalaPsiElement]("var f: Int").findChildrenByType(tCOLON).head

  def createComma(): PsiElement =
    createFile(",").findChildrenByType(tCOMMA).head

  def createLBrace(): PsiElement =
    parseTopLevelElement[ScBlockExpr]("{}").getLBrace.get

  def createRBrace(): PsiElement =
    parseTopLevelElement[ScBlockExpr]("{}").getRBrace.get

  def createAssign(): PsiElement =
    parseTopLevelElement[ScPatternDefinition]("val x = 0").findFirstChildByType(tASSIGN).get

  def createWithKeyword(): PsiElement =
    createFile("class A extends B with C")
      .typeDefinitions
      .headOption
      .flatMap(_.extendsBlock.templateParents)
      .flatMap(_.findLastChildByTypeScala[PsiElement](ScalaTokenTypes.kWITH))
      .get

  def createWildcardPattern(): ScWildcardPattern =
    attach {
      val element = parseTopLevelElement[PsiElement]("val _ = x")
      element.getChildren.apply(2).getFirstChild.asInstanceOf[ScWildcardPattern]
    }

  def createScalaDocMonospaceSyntax(@NonNls text: String): ScDocSyntaxElement =
    attach(parseDocSyntax("`", text, "`"))

  def createScalaDocLinkSyntax(@NonNls linkContent: String): ScDocSyntaxElement =
    attach(parseDocSyntax("[[", linkContent, "]]"))

  def parseScalaDocComment(@NonNls text: String): ScDocComment =
    attach(parseDocContent(text))

  def createScalaDocHeaderElement(length: Int): PsiElement = {
    // The closing equals signs are wiki syntax, including in Scala 3 comments marked @syntax wiki.
    val text = s"/**=header${StringUtils.repeat("=", length)}\n * @syntax wiki\n */"
    val comment = parseDocComment(text)
    val paragraph = PsiTreeUtil.findChildOfType(comment, classOf[ScDocParagraph])
    val headerElement = paragraph.getFirstChild
    val result = headerElement.getLastChild
    result
  }

  def createScalaDocWhiteSpaceWithNewLine(): PsiElement = {
    val node = parseDocComment(s"/**\n *\n*/").getNode
    node.getChildren(null)(1).getPsi
  }

  def createScalaDocLeadingAsterisk(): PsiElement =
    parseDocContent(" *").getNode.getChildren(null)(2).getPsi

  def createScalaDocSimpleData(@NonNls text: String): PsiElement =
    parseDocComment(s"/**$text*/").getNode.getChildren(null)(1).getPsi

  def createScalaDocTagValue(@NonNls text: String): PsiElement =
    attachIfScala(parseDocComment(s"/** @param $text description */").getTags.head.getValueElement)

  def createScalaDocTagName(@NonNls name: String): PsiElement =
    parseDocComment(s"/** @$name x */").getTags.head.getNameElement

  def createScalaDocLinkValue(@NonNls text: String): ScDocResolvableCodeReference =
    attach(PsiTreeUtil.findChildOfType(parseDocComment(s"/**[[$text]]*/"), classOf[ScDocResolvableCodeReference]))

  def createXmlEndTag(@NonNls tagName: String): ScXmlEndTag =
    attach(createFile(s"val a = <$tagName></$tagName>")
      .getFirstChild.getLastChild.getFirstChild.getLastChild.asInstanceOf[ScXmlEndTag])

  def createXmlStartTag(@NonNls tagName: String, @NonNls attributes: String = ""): ScXmlStartTag =
    attach(createFile(s"val a = <$tagName$attributes></$tagName>")
      .getFirstChild.getLastChild.getFirstChild.getFirstChild.asInstanceOf[ScXmlStartTag])

  def createInterpolatedStringPrefix(@NonNls prefix: String): PsiElement =
    parseTopLevelElement[PsiElement](prefix + "\"blah\"").getFirstChild

  def createEquivalentMethodCall(infix: ScInfixExpr): ScMethodCall = {
    val ScInfixExpr.withAssoc(base, ElementText(operationText), argument) = infix

    val clauseText = argument match {
      case _: ScTuple | _: ScParenthesisedExpr | _: ScUnitExpr => argument.getText
      case ScOptionalBracesOwner.withColon(colon) =>
        val body = argument.getText.substring(colon.getStartOffsetInParent + 1)
        argument match {
          case ScBlock(_: ScExpression) => s"$body\n".parenthesize()
          case _                       => s" {$body\n}"
        }
      case ElementText(text) => text.parenthesize()
    }

    val typeArgText = infix.typeArgs.map(_.getText).getOrElse("")
    val exprText = s"(${base.getText}).$operationText$typeArgText$clauseText"

    val exprA = factoryInPlaceOf(base).createExpression(base.getText)

    val methodCall = createExpression(exprText)
    val referenceExpression = methodCall match {
      case ScMethodCall(reference: ScReferenceExpression, _) => reference
      case ScMethodCall(ScGenericCall(reference, _), _)      => reference
    }

    referenceExpression.qualifier.foreach {
      _.replaceExpression(exprA, removeParenthesis = true)
    }
    methodCall.asInstanceOf[ScMethodCall]
  }

  def createEquivalentQualifiedReference(postfix: ScPostfixExpr): ScReferenceExpression = {
    val operand = postfix.operand
    val operandText = operand.getText
    val qualRefText = s"($operandText).${postfix.operation.getText}"
    val expr = createExpression(qualRefText).asInstanceOf[ScReferenceExpression]
    val qualWithoutPars = factoryInPlaceOf(operand).createExpression(operandText)
    expr.qualifier.foreach(_.replaceExpression(qualWithoutPars, removeParenthesis = true))
    expr
  }

  private def factoryInPlaceOf(original: PsiElement): ScalaPsiFactory =
    ScalaPsiFactory.inPlaceOf(original).withFeatures(features).withPsiEvents(psiEventsEnabled).withStrictness(strict)

  def parseElement[E <: ScalaPsiElement: ClassTag](text: String)(rule: ScalaPsiBuilder => Any): E = parse[E](text)(rule)

  /** Member generation shares this factory's language and context; it is separate from fragment parsing. */
  def members: ScalaMemberFactory = new ScalaMemberFactory(this)

  private def parse[E <: ScalaPsiElement: ClassTag](text: String)(rule: ScalaPsiBuilder => Any): E =
    created[E](text) {
      parseSyntheticFile(text.trim)(builder => {
        rule(builder)
        if (strict && !builder.eof()) throw ScalaPsiElementCreationException(classTag[E].runtimeClass.getSimpleName, text)
      })(_.getFirstChild)
    }

  private def created[E <: ScalaPsiElement: ClassTag](text: String)(create: => PsiElement): E = {
    val element = try create catch {
      // Parser recipes extract their fragment using casts and collection operations.
      // Normalize these extraction failures at the typed boundary, without catching cancellation.
      case cause @ (_: ClassCastException | _: NoSuchElementException) =>
        throw ScalaPsiElementCreationException(classTag[E].runtimeClass.getSimpleName, text, cause = cause)
    }
    element match {
      case result: E if isAccepted(result, text) => attach(result)
      case _ => throw ScalaPsiElementCreationException(classTag[E].runtimeClass.getSimpleName, text)
    }
  }

  /** Incomplete code is accepted unless the creation runs inside [[ifWellFormed]]. */
  private def isAccepted(element: PsiElement, text: String): Boolean =
    !strict || {
      val source = convertLineSeparators(text)
      !PsiTreeUtil.hasErrorElements(element) &&
        (element.textMatches(source.trim) || element.textMatches(source.stripTrailing()))
    }

  private def attachIfScala[E <: PsiElement](element: E): E = {
    element match {
      case scalaElement: ScalaPsiElement => attach(scalaElement)
      case _ =>
    }
    element
  }

  private[impl] def attach[E <: ScalaPsiElement](element: E): E = {
    element.context = fragmentContext.orNull
    element.child = representedElement.orNull
    element
  }

  // Raw parsing helpers retain synthetic wrapper parents and may accept incomplete PSI.
  // Attach fragment context only after extracting and, where required, validating the result.
  private def parseTopLevelElement[E <: PsiElement](@NonNls text: String): E =
    createFile(text.trim).getFirstChild.asInstanceOf[E]

  private def parseExpression(@NonNls text: String, exact: Boolean): ScExpression = {
    // Ignore surrounding whitespace when matching the expression extracted from its wrapper.
    val TrimmedText = text.trim
    val inParentheses = parseValueExpression(s"val b = ($text)")
    inParentheses match {
      case ScParenthesisedExpr(e@ElementText(TrimmedText)) => e
      case _ =>
        // Fallback for better Scala 3 indentation-based syntax support. See ScalaPsiFactoryTest, SCL-21596
        parseValueExpression(s"val b = {\n$text\n}") match {
          case ScBlockExpr.Expressions(e@ElementText(TrimmedText)) => e
          // An indented RHS with several statements is itself a block. Its leading newline
          // and indentation are part of the PSI text stored in property and parameter stubs.
          case _ if features.isScala3 && text.takeWhile(_.isWhitespace).contains('\n') =>
            parseValueExpression(s"val b =$text")
          case _ =>
            inParentheses match {
              // Unbalanced text, such as an unterminated string or an unclosed bracket, consumes the closing
              // parenthesis of the wrapper, so that the expression extends past the given text.
              case parentheses @ ScParenthesisedExpr(e)
                if !exact && !hasClosingParenthesis(parentheses) && e.getText.startsWith(TrimmedText) => e
              // Throw exception early if can't create an expression
              case _ => throw ScalaPsiElementCreationException("expression", text)
            }
        }
    }
  }

  private def hasClosingParenthesis(expression: ScParenthesisedExpr): Boolean =
    expression.getLastChild.getNode.getElementType == tRPARENTHESIS

  private def parseValueMember(
    name: String,
    typeName: String,
    @Nullable body: ScExpression,
    modifiers: String = "",
    isVariable: Boolean = false,
  ): ScMember = {
    def stmtText(@Nullable expr: ScBlockStatement): String = expr match {
      case block @ ScBlock(st: ScExpression) if !block.hasRBrace =>
        stmtText(st)
      case block: ScBlock if !block.hasRBrace =>
        val start = block.getColon.fold(0)(_.getStartOffsetInParent + 1)
        s"{\n${block.getText.substring(start)}\n}"
      case WithParenthesesStripped(fun @ ScFunctionExpr(parSeq, Some(result))) =>
        val paramText = parSeq match {
          case Seq(parameter) if parameter.typeElement.isDefined && parameter.getPrevSiblingNotWhitespace == null =>
            parameter.getText.parenthesize()
          case _ => fun.params.getText
        }

        val resultText = result match {
          case block: ScBlock if !block.hasRBrace => stmtText(block)
          case _                                 => result.getText
        }
        s"$paramText $functionArrow $resultText"
      case null      => ""
      case statement => statement.getText
    }

    val typedName = typeName match {
      case null | "" => name
      case _         =>
        // throws an exception if type name is incorrect
        parseTypeInVariable(typeName)

        val space = if (isOpCharacter(name.last)) " " else ""
        s"$name$space: $typeName"
    }

    val text =
      s"$modifiers${if (modifiers.isEmpty) "" else " "}${if (isVariable) kVAR else kVAL} $typedName = ${stmtText(body)}"

    parseMember(text)
  }

  private def parseWithReplacedKeyword(valOrVar: ScValueOrVariable, fromToken: IElementType, toToken: IElementType): ScMember =
    parseMember(replaceKeywordTokenIn(valOrVar, fromToken, toToken))

  private def replaceKeywordTokenIn(member: ScMember, fromToken: IElementType = kVAR, toToken: IElementType = kVAL) = {
    val offset = member.findFirstChildByType(fromToken).get.getStartOffsetInParent
    val memberText = member.getText

    memberText.substring(0, offset) +
      toToken +
      memberText.substring(offset + fromToken.toString.length)
  }

  private def parseValueExpression(@NonNls text: String): ScExpression =
    parseMember(text) match {
      case ScPatternDefinition.expr(body) => body
      case _                              => throw ScalaPsiElementCreationException("expression", text)
    }

  private def parseSyntheticFile[R <: PsiElement](text: String)(parse: ScalaPsiBuilder => Any)(extract: ScalaFile => R): R = {
    val source = convertLineSeparators(text)
    val language = if (features.isScala3) Scala3Language.INSTANCE else ScalaLanguage.INSTANCE
    val lightVirtualFile = new LightVirtualFile("dummy.scala", "")
    val fileViewProviderFactory = LanguageFileViewProviders.INSTANCE.forLanguage(language)
    val viewProvider =
      fileViewProviderFactory.createFileViewProvider(lightVirtualFile, language, PsiManager.getInstance(project), psiEventsEnabled)

    val scalaFile = new ScalaFileImpl(viewProvider)
    // Otherwise the view provider creates and parses a file of its own when asked for its PSI,
    // for example by a LocalSearchScope, and that file would not have these features.
    viewProvider match {
      case provider: SingleRootFileViewProvider => provider.forceCachedPsi(scalaFile)
      case _ =>
    }
    scalaFile.putUserData(SyntheticFileKey, true)

    val parserDefinition = LanguageParserDefinitions.INSTANCE.forLanguage(language)
    val chameleon = scalaFile.getTreeElement
    val delegate = PsiBuilderFactory.getInstance.createBuilder(
      project,
      chameleon,
      parserDefinition.createLexer(project),
      language,
      source
    )
    val builder = ScalaPsiBuilderFactory.create(delegate, features.isScala3, Some(features))
    val marker = builder.mark()
    parse(builder)
    while (!builder.eof()) builder.advanceLexer()
    marker.done(parserDefinition.getFileNodeType)

    val first = builder.getTreeBuilt.getFirstChildNode.asInstanceOf[TreeElement]
    chameleon.getFirstChildNode
    if (first ne null) {
      val valueBefore = scalaFile.incrementModificationCounterOnSubtreeChange
      scalaFile.incrementModificationCounterOnSubtreeChange = false
      try chameleon.rawAddChildren(first) finally {
        scalaFile.incrementModificationCounterOnSubtreeChange = valueBefore
      }
    }

    val result = extract(scalaFile)
    CodeEditUtil.setNodeGeneratedRecursively(chameleon, true)
    ScalaFeatures.setAttachedScalaFeatures(scalaFile, features)
    fileContext.foreach(scalaFile.context = _)
    result
  }

  private def parseTypeInVariable(@NonNls text: String): ScTypeElement =
    createFile(s"var f: $text".trim).getLastChild.getLastChild match {
      case typeElement: ScTypeElement => typeElement
      case _                          => throw ScalaPsiElementCreationException("type element", text)
    }

  private def parseTemplateDefinition(text: String): ScTemplateDefinition =
    parseSyntheticFile(text.trim)(top.TmplDef.parse(using _))(_.getFirstChild.asInstanceOf[ScTemplateDefinition])

  private def parseDocComment(@NonNls prefix: String): ScDocComment = {
    val definition = parseTopLevelElement[ScClass](s"$prefix class a")
    definition.docComment.getOrElse {
      throw ScalaPsiElementCreationException("scaladoc comment", prefix)
    }
  }

  private def parseDocSyntax(@NonNls left: String, @NonNls text: String, @NonNls right: String): ScDocSyntaxElement = {
    val comment = parseDocContent(s"$left$text$right")
    val paragraph = PsiTreeUtil.findChildOfType(comment, classOf[ScDocParagraph])
    val result = PsiTreeUtil.findChildOfType(paragraph, classOf[ScDocSyntaxElement])
    result
  }

  private def parseDocContent(@NonNls text: String): ScDocComment =
    parseDocComment(s"/**\n$text\n*/")

  /** Nest a fragment without changing the contents of multiline strings or comments. */
  private[impl] def indentCode(text: String, indent: String): String = {
    if (!text.contains('\n')) return indent + text

    val result = new StringBuilder(indent)
    val lexer = new ScalaLexer(features.isScala3)
    lexer.start(text)
    while (lexer.getTokenType != null) {
      val tokenText = lexer.getTokenText
      if (lexer.getTokenType == tWHITE_SPACE_IN_LINE) result.append(tokenText.replace("\n", "\n" + indent))
      else result.append(tokenText)
      lexer.advance()
    }
    result.result()
  }

  private[impl] def parseTemplateWithBody(kind: TemplateDefKind, body: String, forceBraces: Boolean): ScTemplateDefinition = {
    val text = templateDefinitionText(kind, "td", "\n" + indentCode(body, "  ") + "\n", false, forceBraces)
    // An outdent lets the parser mark even a zero-width body after `given T with`.
    parseTemplateDefinition(if (kind == TemplateDefKind.Given && body.isBlank) s"$text\n;" else text)
  }

  private[impl] def parseMember(@NonNls text: String): ScMember = {
    // We need to force braces here, otherwise the indentation needs to be correct in `text`
    // If we would adjust it ourselves, we change the intended indentation of text, that leads to problems downstream
    val clazz = parseTemplateDefinition(templateDefinitionText(
      TemplateDefKind.Class, "td", s"\n$text\n", false, true
    ))
      .asInstanceOf[ScClass]
    clazz.members.head
  }

  private def templateDefinitionText(
    kind: TemplateDefKind,
    name: String,
    body: String,
    needsBlock: Boolean,
    forceBraces: Boolean,
  ): String = {
    val text = new StringBuilder().append(kind.keyword).append(" ").append(name)
    if (needsBlock || body.nonEmpty) {
      val braceless = !forceBraces && project.indentationBasedSyntaxEnabled(features)
      if (kind == TemplateDefKind.Given) {
        text.append(" with")
        if (!braceless) text.append(" {")
      } else text.append(if (braceless) ":" else " {")
      text.append(body)
      if (!braceless) text.append("}")
      else {
        if (!body.endsWith('\n')) text.append("\n")
        if (needsBlock) text.append("end ").append(if (kind == TemplateDefKind.Given) kind.keyword else name)
      }
    }
    text.result()
  }
}

object ScalaPsiFactory {
  private val SyntheticFileKey: Key[true] = Key.create("SCALA_SYNTHETIC_FILE_KEY")
  private[scala] def isSyntheticFile(file: PsiFile): Boolean = SyntheticFileKey.isIn(file)

  // The legacy feature provider also returns a PSI context. This factory models that relationship explicitly.
  @tailrec
  private def languageFeatures(features: ScalaFeatures): ScalaFeatures = features match {
    case ScalaFeatures.PsiContextFeatures(_, delegate) => languageFeatures(delegate)
    case other => other
  }

  private def featuresOf(element: PsiElement): ScalaFeatures =
    languageFeatures(ScalaFeaturesProvider.featuresFor(element))

  def detached(using projectContext: ProjectContext): ScalaPsiFactory =
    detached(ScalaFeatures.default)

  def detached(features: ScalaFeatures)(using projectContext: ProjectContext): ScalaPsiFactory =
    detached(projectContext, features)

  /** A standalone syntax tree, with no external semantic parent or represented element. */
  def detached(project: Project, features: ScalaFeatures): ScalaPsiFactory =
    new ScalaPsiFactory(project, languageFeatures(features), None, None, None)

  /**
   * Connects the synthetic file to an external environment, retaining the fragment's synthetic parents.
   * Use this when the enclosing generated declarations are part of the intended resolution environment.
   */
  def inFileContext(context: PsiElement): ScalaPsiFactory = {
    require(context != null, "A file context is required; use detached for standalone PSI")
    new ScalaPsiFactory(context.getProject, featuresOf(context), Some(context), None, None)
  }

  /** The generated fragment has `parent` as its semantic parent, without representing an existing child. */
  def inContext(parent: PsiElement): ScalaPsiFactory = {
    require(parent != null, "A semantic parent is required; use detached for standalone PSI")
    new ScalaPsiFactory(parent.getProject, featuresOf(parent), Some(parent), Some(parent), None)
  }

  /**
   * Analyze a generated fragment as if it occupied the position of `original`, which may itself be synthetic.
   * For example, an expression created in place of a call argument gets that argument's expected type.
   */
  def inPlaceOf(original: PsiElement): ScalaPsiFactory = {
    require(original != null, "An original PSI element is required")
    val parent = Option(original.getContext)
    new ScalaPsiFactory(original.getProject, featuresOf(original), parent, parent, Some(original))
  }

  /** Catches creation failures only; cancellation and unrelated exceptions propagate. */
  def attempt[E](create: => E): Option[E] =
    try Some(create) catch {
      case _: ScalaPsiElementCreationException => None
    }

  sealed abstract class TemplateDefKind(val keyword: ScalaKeywordTokenType)
  object TemplateDefKind {
    // Add more if needed
    case object Class extends TemplateDefKind(ScalaTokenType.ClassKeyword)
    case object Trait extends TemplateDefKind(ScalaTokenType.TraitKeyword)
    case object Object extends TemplateDefKind(ScalaTokenType.ObjectKeyword)
    case object Given extends TemplateDefKind(ScalaTokenType.GivenKeyword)
  }

  case class ExtensionMethodConstructionInfo(
    signature: PhysicalMethodSignature,
    needsOverrideModifier: Boolean,
    @NonNls body: String,
  )

  final class ScalaPsiElementCreationException(message: String, @Nullable cause: Throwable)
    extends IncorrectOperationException(message, cause)

  private[impl] object ScalaPsiElementCreationException {

    def apply(@NonNls kind: String,
              @NonNls text: String,
              @Nullable context: PsiElement = null,
              @Nullable cause: Throwable = null): ScalaPsiElementCreationException = {
      val contextSuffix = context match {
        case null => ""
        case _ => "; with context: " + context.getText
      }
      new ScalaPsiElementCreationException(s"Cannot create $kind from text: $text$contextSuffix", cause)
    }
  }

}
