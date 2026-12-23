package org.jetbrains.plugins.scala.lang.psi.impl.statements
package params

import com.intellij.lang.ASTNode
import com.intellij.psi._
import com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.annotations.Nullable
import org.jetbrains.plugins.scala.ScalaBundle
import org.jetbrains.plugins.scala.extensions.{ObjectExt, PsiElementExt, ifReadAllowed}
import org.jetbrains.plugins.scala.lang.TokenSets
import org.jetbrains.plugins.scala.lang.lexer.ScalaTokenTypes
import org.jetbrains.plugins.scala.lang.parser.ScalaElementType
import org.jetbrains.plugins.scala.lang.psi.{ScalaDeprecatedNameAnnotation, ScalaPsiUtil}
import org.jetbrains.plugins.scala.lang.psi.api.ScalaElementVisitor
import org.jetbrains.plugins.scala.lang.psi.api.base.ScMethodLike
import org.jetbrains.plugins.scala.lang.psi.api.base.types.ScTypeElement
import org.jetbrains.plugins.scala.lang.psi.api.expr._
import org.jetbrains.plugins.scala.lang.psi.api.statements.params._
import org.jetbrains.plugins.scala.lang.psi.api.toplevel.ScNamedElement
import org.jetbrains.plugins.scala.lang.psi.api.toplevel.typedef.ScGiven
import org.jetbrains.plugins.scala.lang.psi.impl.ScalaStubBasedElementImpl
import org.jetbrains.plugins.scala.lang.psi.impl.statements.params.ParameterExpectedTypesUtil._
import org.jetbrains.plugins.scala.lang.psi.stubs._
import org.jetbrains.plugins.scala.lang.psi.stubs.elements.signatures.ScParamElementType
import org.jetbrains.plugins.scala.lang.psi.types.FunctionTypeMarker.ContextFunctionN
import org.jetbrains.plugins.scala.lang.psi.types._
import org.jetbrains.plugins.scala.lang.psi.types.api.{Nothing, TupleType}
import org.jetbrains.plugins.scala.lang.psi.types.result._
import org.jetbrains.plugins.scala.lang.refactoring.util.ScalaNamesUtil
import org.jetbrains.plugins.scala.lang.resolve.ScalaResolveResult

import org.jetbrains.plugins.scala.project.ProjectPsiElementExt
import scala.annotation.tailrec

class ScParameterImpl protected(
  stub: ScParameterStub,
  nodeType: ScParamElementType[? <: ScParameter],
  node: ASTNode
) extends ScalaStubBasedElementImpl(
  stub,
  nodeType,
  node
) with ScParameter {

  def this(node: ASTNode) = this(null, null, node)

  def this(stub: ScParameterStub) = this(stub, ScalaElementType.PARAM, null)

  override def toString: String = "Parameter: " + ifReadAllowed {
    if (nameId != null)
      name
    else
      ScNamedElement.AnonymousPlaceholder
  }("")

  override def isCallByNameParameter: Boolean = byStubOrPsi(_.isCallByNameParameter)(paramType.exists(_.isCallByNameParameter))

  override def deprecatedName: Option[String] = declaredDeprecatedName.collect {
    case ScalaDeprecatedNameAnnotation.Declaration.OldName(oldName, form) if isReadByCompiler(form) => oldName
  }

  override def isNameDeprecated: Boolean = declaredDeprecatedName.exists {
    // The text of a Scala 2 class file does not always have the arguments of the annotation
    case ScalaDeprecatedNameAnnotation.Declaration.NoName                 => !isInCompiledFile || this.isInScala3File
    case ScalaDeprecatedNameAnnotation.Declaration.OldName(oldName, form) =>
      !isReadByCompiler(form) ||
        oldName == ScalaDeprecatedNameAnnotation.NoNameText ||
        ScalaNamesUtil.equivalent(oldName, name)
  }

  private def isReadByCompiler(form: ScalaDeprecatedNameAnnotation.Form): Boolean = form match {
    case ScalaDeprecatedNameAnnotation.Form.Literal                    => true
    // The version is the one of the module that declares the parameter, and is not known in a library
    case ScalaDeprecatedNameAnnotation.Form.SymbolApplication          =>
      this.scalaMinorVersion.forall(ScalaDeprecatedNameAnnotation.readsSymbolApplication)
    case ScalaDeprecatedNameAnnotation.Form.QualifiedSymbolApplication => !this.isInScala3File
  }

  override def declaredDeprecatedName: Option[ScalaDeprecatedNameAnnotation.Declaration] = byStubOrPsi(_.declaredDeprecatedName) {
    // by-text heuristic is used because this method is called during stub creation,
    // so actual resolving of an annotation causes deadlock

    val deprecatedNameAnnotations = annotations.filter(_.typeElement.getText.contains("deprecatedName"))

    // Of several annotations, the compilers read one only, and do not fall back to another one
    val annotationReadByCompiler =
      if (this.isInScala3File) deprecatedNameAnnotations.lastOption
      else deprecatedNameAnnotations.headOption

    annotationReadByCompiler.flatMap { annotation =>
      val arguments = annotation.constructorInvocation.args.fold(Seq.empty[ScExpression])(_.exprs)
      ScalaDeprecatedNameAnnotation.declarationIn(arguments)
    }
  }

  /**
   * @return `param` - in `def foo(param: Int)`<br>
   *         `null` - in anonymous context parameter: `def foo(using Int)`
   */
  @Nullable
  override def nameId: PsiElement =
    findChildByType[PsiElement](TokenSets.ID_SET)

  override protected def nameInner: String = {
    val nameId = this.nameId
    if (nameId != null)
      nameId.getText
    else {
      //Anonimous Scala 3 using parameter (example: `(using String)`)
      //Compiler uses `x$N` names for anonimous parameters, where `N` - position of the parameter among all parameters
      s"x$$${index + 1}"
    }
  }

  override def isImplicit: Boolean = {
    val clause = PsiTreeUtil.getParentOfType(this, classOf[ScParameterClause])
    clause != null && clause.isImplicit || (owner match {
      case _: ScGiven          => true
      case fun: ScFunctionExpr => fun.isContext
      case _                   => false
    })
  }

  override def isInClauseWithImplicit: Boolean = {
    val clause = PsiTreeUtil.getParentOfType(this, classOf[ScParameterClause])
    if (clause == null) return false
    clause.hasImplicitKeyword
  }

  override def isInClauseWithUsing: Boolean = {
    val clause = PsiTreeUtil.getParentOfType(this, classOf[ScParameterClause])
    if (clause == null) return false
    clause.hasUsingKeyword
  }

  override def isInContextFunction: Boolean = owner match {
    case fun: ScFunctionExpr => fun.isContext
    case _                   => false
  }

  override def isGivenConditional: Boolean = owner.is[ScGiven]

  override def isAnonymous: Boolean =
    byPsiOrStub(nameId == null)(_.isAnonymous)

  override def getTypeElement: PsiTypeElement = null

  override def typeElement: Option[ScTypeElement] = byPsiOrStub(paramType.flatMap(_.typeElement.toOption))(_.typeElement)

  override def `type`(): TypeResult = {
    def success(t: ScType): TypeResult = Right(t)
    //todo: this is very error prone way to calc type, when usually we need real parameter type
    getStub match {
      case null =>
        typeElement match {
          case None if baseDefaultParam =>
            getActualDefaultExpression match {
              case Some(t) => success(t.`type`().getOrNothing)
              case None => success(Nothing)
            }
          case None => expectedParamType.map(_.unpackedType) match {
            case Some(t) => success(t)
            case None => success(Nothing)
          }
          case Some(e) => e.`type`()
        }
      case paramStub =>
        //noinspection InstanceOf
        paramStub.typeText match {
          case None if paramStub.getParentStub != null && paramStub.getParentStub.getParentStub != null &&
            paramStub.getParentStub.getParentStub.getParentStub.isInstanceOf[ScFunctionStub[?]] =>
            Failure(ScalaBundle.message("cannot.infer.type"))
          case None => Failure(ScalaBundle.message("wrong.stub.problem")) //shouldn't be
          case Some(_: String) => paramStub.typeElement match {
            case Some(te) => te.`type`()
            case None => Failure(ScalaBundle.message("wrong.type.element"))
          }
        }
    }
  }

  override def expectedParamType: Option[ScType] = getContext match {
    case clause: ScParameterClause => clause.getContext.getContext match {
      case fn: ScFunctionExpr =>
        val functionLikeType = FunctionLikeType(this)
        val eTpe             = fn.expectedType(fromUnderscore = false)
        val idx              = clause.parameters.indexOf(this)
        val isUnderscoreFn   = ScUnderScoreSectionUtil.isUnderscoreFunction(fn)

        @tailrec
        def extractFromFunctionType(tpe: ScType, checkDeep: Boolean = false): Option[ScType] =
          tpe match {
            case functionLikeType(ContextFunctionN, retTpe, _) if !fn.isContext => extractFromFunctionType(retTpe, checkDeep)
            case functionLikeType(_, retTpe, _) if checkDeep => extractFromFunctionType(retTpe)
            case functionLikeType(_, _, Seq(TupleType(paramTpes)))
              if this.isInScala3Module && clause.parameters.size == paramTpes.size =>
              val pt = paramTpes(idx)

              if (isFullyDefined(pt)) pt.removeAbstracts.toOption
              else                    None
            case functionLikeType(_, _, paramTpes) =>
              paramTpes.lift(idx).flatMap(tpe =>
                if (isFullyDefined(tpe)) tpe.removeAbstracts.toOption
                else                     None
              )
            case _ => None
          }

        val maybeExpectedParamTpe = eTpe.flatMap(extractFromFunctionType(_, isUnderscoreFn))
        maybeExpectedParamTpe.orElse {
          val findArg: Seq[ScExpression] => Option[ScExpression] = _.find(_.textMatches(name))
          fn.result.flatMap(inferExpectedParamTypeUndoingEtaExpansion(_, findArg))
        }
      case _ => None
    }
  }

  override def baseDefaultParam: Boolean = byStubOrPsi(_.isDefaultParameter)(findChildByType(ScalaTokenTypes.tASSIGN) != null)

  override def isRepeatedParameter: Boolean = byStubOrPsi(_.isRepeated)(paramType.exists(_.isRepeatedParameter))

  override def getActualDefaultExpression: Option[ScExpression] = byPsiOrStub(findChild[ScExpression])(_.bodyExpression)

  override def getNavigationElement: PsiElement = {
    val maybeResult = owner match {
      case m: ScMethodLike =>
        m.getNavigationElement match {
          case `m` => None
          case other: ScMethodLike =>
            other.effectiveParameterClauses
              .flatMap(_.effectiveParameters)
              .find(_.name == name)
          case _ => None
        }
      case _ => None
    }

    maybeResult
      .orElse(ScalaPsiUtil.findSyntheticContextBoundInfo(this).map(_.contextType))
      .getOrElse(this)
  }

  override protected def acceptScala(visitor: ScalaElementVisitor): Unit = {
    visitor.visitParameter(this)
  }
}

object ParameterExpectedTypesUtil {
  def isFullyDefined(tpe: ScType): Boolean = !tpe.subtypeExists {
    case FullyAbstractType() => true
    case _                   => false
  }

  /**
   * When typing a parameter of function literal of if we failed to infer an expected type
   * from an expected type of a corresponding function literal
   * (e.g. because there were multiple overloaded alternatives for `f` w/o matching parameter types)
   * try inferring it from the usage of this parameter in the (non-polymorphic) function call.
   */
  def inferExpectedParamTypeUndoingEtaExpansion(
    resultExpr: ScExpression,
    findArg:    Seq[ScExpression] => Option[ScExpression]
  ): Option[ScType] = {
    val maybeInvokedAndArgs = resultExpr match {
      case MethodInvocation(inv: ScReferenceExpression, args)          => (inv, args).toOption
      case ScBlock(MethodInvocation(inv: ScReferenceExpression, args)) => (inv, args).toOption
      case _                                                           => None
    }

    for {
      (inv, args)  <- maybeInvokedAndArgs
      targetMethod <- inv.bind().collect { case ScalaResolveResult(m: PsiMethod, _) => m }
      if !targetMethod.hasTypeParameters // if the function is polymorphic -- bail out
      targetArg <- findArg(args)
      eTpe      <- targetArg.expectedType(false)
    } yield eTpe
  }
}
