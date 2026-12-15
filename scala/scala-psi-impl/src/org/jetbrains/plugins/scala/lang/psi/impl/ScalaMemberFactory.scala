package org.jetbrains.plugins.scala.lang.psi.impl

import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.psi.{PsiClass, PsiMethod}
import com.intellij.psi.impl.compiled.ClsParameterImpl
import com.intellij.psi.javadoc.PsiDocComment
import org.jetbrains.plugins.scala.extensions._
import org.jetbrains.plugins.scala.lang.lexer.ScalaModifier
import org.jetbrains.plugins.scala.lang.psi.api.statements._
import org.jetbrains.plugins.scala.lang.psi.api.statements.params._
import org.jetbrains.plugins.scala.lang.psi.api.toplevel.{ScModifierListOwner, ScTypedDefinition}
import org.jetbrains.plugins.scala.lang.psi.api.toplevel.typedef.{ScMember, ScTemplateDefinition, ScTypeDefinition}
import org.jetbrains.plugins.scala.lang.psi.types._
import org.jetbrains.plugins.scala.lang.psi.types.api.designator.ScDesignatorType
import org.jetbrains.plugins.scala.lang.psi.types.api.presentation.TypeParamsRenderer
import org.jetbrains.plugins.scala.lang.psi.types.recursiveUpdate.ScSubstitutor
import org.jetbrains.plugins.scala.lang.psi.types.result._
import org.jetbrains.plugins.scala.lang.lexer.ScalaIdentifiers.isIdentifier
import org.jetbrains.plugins.scala.project.ProjectContext

/** Code generation from existing member signatures, using the enclosing PSI factory's configuration. */
final class ScalaMemberFactory private[impl] (factory: ScalaPsiFactory) {
  import ScalaPsiFactory.{ExtensionMethodConstructionInfo, TemplateDefKind}
  import ScalaMemberFactory._
  import org.jetbrains.plugins.scala.lang.lexer.ScalaTokenTypes._
  import org.jetbrains.plugins.scala.lang.psi.ScalaPsiUtil._
  import org.jetbrains.plugins.scala.lang.refactoring.util.ScalaNamesUtil._

  private implicit val projectContext: ProjectContext = factory.project

  def methodFromSignature(
    signature: PhysicalMethodSignature,
    body: String,
    withComment: Boolean = true,
    withAnnotation: Boolean = true,
  ): ScFunction =
    factory.attach(parseMethodFromSignature(signature, body, withComment, withAnnotation))

  def overrideMethod(
    signature: PhysicalMethodSignature,
    needsOverrideModifier: Boolean,
    body: String,
    withComment: Boolean = true,
    withAnnotation: Boolean = true,
  ): ScFunction =
    factory.attach {
      val function = parseMethodFromSignature(signature, body, withComment, withAnnotation)
      addModifiersFromSignature(function, signature, needsOverrideModifier)
      function
    }

  def overrideExtensionMethods(
    methods: Seq[ExtensionMethodConstructionInfo],
    wrapMultipleExtensionsWithBraces: Boolean,
    withComment: Boolean = true,
  ): ScExtension =
    factory.attach(parseOverrideExtension(
      methods,
      wrapMultipleExtensionsWithBraces,
      withComment,
      addNewLineAfterExtensionSignature = true
    ))

  def overrideExtensionMethod(
    method: ExtensionMethodConstructionInfo,
    wrapMultipleExtensionsWithBraces: Boolean,
    withComment: Boolean = true,
  ): ScExtension =
    factory.attach(parseOverrideExtension(
      Seq(method),
      wrapMultipleExtensionsWithBraces,
      withComment,
      addNewLineAfterExtensionSignature = withComment && method.signature.method.firstChild.exists(_.is[PsiDocComment])
    ))

  def overrideType(alias: ScTypeAlias, substitutor: ScSubstitutor, needsOverrideModifier: Boolean, comment: String = "")
                  (implicit context: Context): ScTypeAlias =
    factory.attach {
      val typeSign = overrideTypeSignature(alias, substitutor, needsOverrideModifier)
      factory.parseTemplateWithBody(TemplateDefKind.Class, s"$comment $typeSign", forceBraces = true).aliases.head
    }

  def overrideVariable(
    variable: ScTypedDefinition,
    substitutor: ScSubstitutor,
    needsOverrideModifier: Boolean,
    isVal: Boolean,
    comment: String = "",
    withBody: Boolean = true,
  ): ScMember =
    factory.attach(parseOverrideVariable(
      variable, substitutor, needsOverrideModifier, isVal, comment, withBody,
    ))

  def overrideVariableInClass(
    variable: ScTypedDefinition,
    substitutor: ScSubstitutor,
    needsOverrideModifier: Boolean,
    isVal: Boolean,
    clazz: ScTemplateDefinition,
    comment: String = "",
    withBody: Boolean = true,
  ): ScMember =
    factory.attach {
      val member = parseOverrideVariable(
        variable,
        substitutor,
        needsOverrideModifier,
        isVal,
        comment,
        withBody
      )

      clazz match {
        case td: ScTypeDefinition => member.syntheticContainingClass = td
        case _                    =>
      }

      member
    }

  private def parseMethodFromSignature(
    signature: PhysicalMethodSignature,
    body: String,
    withComment: Boolean,
    withAnnotation: Boolean,
  ): ScFunction = {
    val builder = new StringBuilder()

    val PhysicalMethodSignature(method, substitutor) = signature: @unchecked

    if (withComment) {
      appendCommentText(builder, method)
    }

    if (withAnnotation) {
      val annotations = method match {
        case function: ScFunction => function.annotations.map(_.getText)
        case _                    => Seq.empty
      }

      annotations.foreach(builder.append)
      if (annotations.nonEmpty) builder.append("\n")
    }

    appendMethodSignatureText(method, substitutor)(builder)

    builder
      .append(" ")
      .append(tASSIGN)
      .append(" ")
      .append(body)

    factory.parseTemplateWithBody(TemplateDefKind.Class, builder.toString, forceBraces = true).functions.head
  }

  private def appendCommentText(builder: StringBuilder, method: PsiMethod): Unit =
    method.firstChild.filterByType[PsiDocComment].foreach { comment =>
      builder.append(comment.getText).append("\n")
    }

  private def parseOverrideExtension(
    extensionMethodsInfos: Seq[ExtensionMethodConstructionInfo],
    wrapMultipleExtensionsWithBraces: Boolean,
    withComment: Boolean,
    addNewLineAfterExtensionSignature: Boolean,
  ): ScExtension = {
    assert(extensionMethodsInfos.nonEmpty)

    val builder = new StringBuilder()

    //Using any extension method to get signature of extension
    val representativeMethod = extensionMethodsInfos.head.signature
    assert(representativeMethod.isExtensionMethod)
    val extensionSignature = representativeMethod.extensionSignature.get
    appendExtensionSignatureText(builder, extensionSignature, representativeMethod.substitutor)

    val addBraces = wrapMultipleExtensionsWithBraces && extensionMethodsInfos.size > 1 ||
      !factory.features.indentationBasedSyntaxEnabled
    if (addBraces)
      builder.append(" {")

    if (addNewLineAfterExtensionSignature)
      builder.append("\n")
    else
      builder.append(" ")

    extensionMethodsInfos.foreach { info =>
      assert(info.signature.isExtensionMethod)

      val PhysicalMethodSignature(method, substitutor) = info.signature: @unchecked

      val definition = new StringBuilder
      if (withComment) appendCommentText(definition, method)
      appendMethodSignatureText(method, substitutor)(definition)
      definition.append(" = ").append(info.body)

      val text = definition.result()
      builder.append(if (addNewLineAfterExtensionSignature) factory.indentCode(text, "    ") else text)
      builder.append("\n")
    }

    if (addBraces) {
      builder.append(" }")
    }

    val text = builder.toString.stripTrailing
    val classBody = factory.parseTemplateWithBody(TemplateDefKind.Class, text, forceBraces = true)
    val extension = classBody.extensions.head

    extension.extensionMethods.zip(extensionMethodsInfos).foreach { case (newMethod, methodConstructionInfo) =>
      addModifiersFromSignature(newMethod, methodConstructionInfo.signature, methodConstructionInfo.needsOverrideModifier)
    }

    extension
  }

  private def appendExtensionSignatureText(builder: StringBuilder, extensionSignature: ExtensionSignatureInfo, substitutor: ScSubstitutor): Unit = {
    builder.append("extension ")

    val typeParams = extensionSignature.typeParams

    val typeParameters: Seq[String] = {
      val renderer = new TypeParamsRenderer(substitutor(_).canonicalText, stripContextTypeArgs = true)

      def buildText(typeParam: ScTypeParam): String =
        renderer.render(typeParam)

      typeParams.map(buildText)
    }

    if (typeParameters.nonEmpty) {
      val typeParametersText = typeParameters.mkString(tLSQBRACKET.toString, ", ", tRSQBRACKET.toString)
      builder.append(typeParametersText)
    }

    appendParameterClausesText(builder, extensionSignature.paramClauses, substitutor)
  }

  private def parseOverrideVariable(
    variable: ScTypedDefinition,
    substitutor: ScSubstitutor,
    needsOverrideModifier: Boolean,
    isVal: Boolean,
    comment: String,
    withBody: Boolean,
  ): ScMember = {
    val body = if (withBody) Some("???") else None
    val variableSign = variableSignatureText(
      variable,
      substitutor,
      body,
      needsOverrideModifier,
      isVal,
    )

    factory.parseMember(s"$comment $variableSign")
  }

  private def addModifiersFromSignature(target: ScFunction, source: PhysicalMethodSignature, addOverride: Boolean): Unit = {
    source.method match {
      case fun: ScFunction =>
        val res = target.getModifierList.replace(fun.getModifierList)
        if (res.getText.nonEmpty) {
          res.getParent.addAfter(factory.createWhitespace(), res)
        }
        target.setModifierProperty(ScalaModifier.ABSTRACT, value = false)
        if (!fun.hasModifierProperty("override") && addOverride) {
          target.setModifierProperty(ScalaModifier.OVERRIDE)
        }

      case m: PsiMethod =>
        var hasOverride = false
        if (m.getModifierList.getNode != null)
          for {modifier <- m.getModifierList.getNode.getChildren(null)} {
            val modText = modifier.getText
            modText match {
              case "override" =>
                hasOverride = true
                target.setModifierProperty("override")
              case "protected" =>
                target.setModifierProperty("protected")
              case "final" =>
                target.setModifierProperty("final")
              case _ =>
            }
          }
        if (addOverride && !hasOverride) {
          target.setModifierProperty("override")
        }
    }
  }

  private def appendMethodSignatureText(method: PsiMethod, substitutor: ScSubstitutor)(myBuilder: StringBuilder): Unit = {
    myBuilder.append(kDEF)
      .append(" ")
      .append(escapeKeyword(method.name))

    method match {
      // Preserve lexical order for Scala 3 interleaved signatures.
      case function: ScFunction =>
        appendSignatureClausesText(myBuilder, function.signatureClauses, substitutor)

      case _ =>
        val typeParameters =
          if (method.hasTypeParameters) {
            for {
              param <- method.getTypeParameters.toSeq
              extendsTypes = param.getExtendsListTypes
              extendsTypesText = if (extendsTypes.nonEmpty) {
                extendsTypes.map { classType =>
                  substitutor(classType.toScType()).canonicalText
                }.mkString(" <: ", " with ", "")
              } else ""
            } yield param.name + extendsTypesText
          } else Seq.empty

        if (typeParameters.nonEmpty) {
          val typeParametersText = typeParameters.mkString(tLSQBRACKET.toString, ", ", tRSQBRACKET.toString)
          myBuilder.append(typeParametersText)
        }

        if (!method.isParameterless || !method.hasQueryLikeName) {
          val params = for (param <- method.parameters) yield {
            val paramName = param.name match {
              case null => param match {
                case param: ClsParameterImpl => param.getStub.getName
                case _ => null
              }
              case x => x
            }

            val pName: String = escapeKeyword(paramName)
            val colon = if (pName.endsWith("_")) " " else ""
            val paramType = {
              val tpe = param.paramType()
              substitutor(tpe)
            }

            val asterisk = if (param.isVarArgs) "*" else ""

            val typeText = paramType match {
              case t if t.isAnyRef => "scala.Any"
              case t => t.canonicalText
            }

            s"$pName$colon: $typeText$asterisk"
          }

          myBuilder.append(params.mkString("(", ", ", ")"))
        }
    }

    val maybeReturnType = method match {
      case function: ScFunction =>
        function.returnType.toOption.map {
          (_, function.isParameterless && function.typeParameters.isEmpty && isIdentifier(method.name + tCOLON))
        }
      case _ =>
        Option(method.getReturnType).map { returnType =>
          (returnType.toScType(), false)
        }
    }

    maybeReturnType match {
      case Some((returnType, flag)) =>
        val typeText = substitutor(returnType).canonicalText match {
          case "_root_.java.lang.Object" => "AnyRef"
          case text => text
        }

        myBuilder.append(if (flag) " " else "")
          .append(tCOLON)
          .append(" ")
          .append(typeText)
      case _ =>
    }
  }

  private def appendSignatureClausesText(builder: StringBuilder, signatureClauses: Seq[ScSignatureClause], substitutor: ScSubstitutor): Unit = {
    val renderer = new TypeParamsRenderer(substitutor(_).canonicalText, stripContextTypeArgs = true)

    signatureClauses.foreach {
      case ScSignatureClause.TypeClause(typeClause) =>
        val typeParameters = typeClause.typeParameters.map(renderer.render)
        if (typeParameters.nonEmpty) {
          builder.append(typeParameters.mkString(tLSQBRACKET.toString, ", ", tRSQBRACKET.toString))
        }
      case ScSignatureClause.TermClause(paramClause) => appendParameterClauseText(builder, paramClause, substitutor)
    }
  }

  private def appendParameterClausesText(builder: StringBuilder, paramClauses: Seq[ScParameterClause], substitutor: ScSubstitutor): Unit =
    paramClauses.foreach(appendParameterClauseText(builder, _, substitutor))

  private def appendParameterClauseText(builder: StringBuilder, paramClause: ScParameterClause, substitutor: ScSubstitutor): Unit = {
    val parameters = paramClause.parameters.map { param =>
      val arrow = if (param.isCallByNameParameter) functionArrow else ""
      val asterisk = if (param.isRepeatedParameter) "*" else ""

      val name = param.name
      val tpe = param.`type`().map(substitutor).getOrAny

      if (param.isAnonymous)
        s"$arrow${tpe.canonicalText}"
      else
        s"$name${colon(name)} $arrow${tpe.canonicalText}$asterisk"
    }

    builder.append("(")
    if (paramClause.hasImplicitKeyword)
      builder.append("implicit ")
    else if (paramClause.hasUsingKeyword)
      builder.append("using ")
    builder.append(parameters.mkString(", "))
    builder.append(")")
  }

  private def colon(name: String): String = (if (isIdentifier(name + tCOLON)) " " else "") + tCOLON + " "

  private def variableSignatureText(
    variable: ScTypedDefinition,
    substitutor: ScSubstitutor,
    body: Option[String],
    needsOverride: Boolean,
    isVal: Boolean,
  ): String = {
    val modOwner: ScModifierListOwner = variable.nameContext match {
      case m: ScModifierListOwner => m
      case _                      => null
    }
    val overrideText =
      if (needsOverride && (modOwner == null || !modOwner.hasModifierProperty("override"))) "override " else ""
    val modifiersText = if (modOwner != null) modOwner.getModifierList.getText + " " else ""
    val keyword =       if (isVal) "val "                                            else "var "
    val name = variable.name
    val colon = this.colon(name)
    val typeText = substitutor(variable.`type`().getOrAny).canonicalText
    s"$overrideText$modifiersText$keyword$name$colon$typeText${body.map(x => " = " + x).getOrElse("")}"
  }
}

object ScalaMemberFactory {
  def overrideTypeSignature(alias: ScTypeAlias, substitutor: ScSubstitutor, needsOverride: Boolean)(implicit context: Context): String =
    try alias match {
      case alias: ScTypeAliasDefinition if !alias.isEffectivelyOpaque =>
        val overrideText = if (needsOverride && !alias.hasModifierProperty("override")) "override " else ""
        val modifiersText = alias.getModifierList.getText
        val typeText = substitutor(alias.aliasedType.getOrAny).canonicalText
        s"$overrideText$modifiersText type ${alias.name} = $typeText"
      case alias: ScTypeAlias =>
        val overrideText = if (needsOverride) "override " else ""
        s"$overrideText${alias.getModifierList.getText} type ${alias.name} = this.type"
    } catch {
      case p: ProcessCanceledException => throw p
      case e: Exception =>
        e.printStackTrace()
        ""
    }

  def standardValue(tpe: ScType): String = {
    val stdTypes = tpe.projectContext.stdTypes
    import stdTypes._

    tpe match {
      case Unit => "()"
      case Boolean => "false"
      case Char | Int | Byte => "0"
      case Long => "0L"
      case Float | Double => "0.0"
      case ScDesignatorType(c: PsiClass) if c.qualifiedName == "java.lang.String" => "\"\""
      case _ => "null"
    }
  }
}
