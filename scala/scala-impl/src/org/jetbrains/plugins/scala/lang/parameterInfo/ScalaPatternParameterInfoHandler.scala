package org.jetbrains.plugins.scala.lang.parameterInfo

import com.intellij.codeInsight.CodeInsightBundle
import com.intellij.lang.parameterInfo._
import com.intellij.psi._
import com.intellij.psi.tree.IElementType
import com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.plugins.scala.ScalaBundle
import org.jetbrains.plugins.scala.extensions._
import org.jetbrains.plugins.scala.lang.lexer.ScalaTokenTypes
import org.jetbrains.plugins.scala.lang.psi.ScalaPsiUtil
import org.jetbrains.plugins.scala.lang.psi.api.ExtractorMatch
import org.jetbrains.plugins.scala.lang.psi.api.base.ScStableCodeReference
import org.jetbrains.plugins.scala.lang.psi.api.base.patterns.ScExtractorPattern.ArgPatternShape
import org.jetbrains.plugins.scala.lang.psi.api.base.patterns.{ScConstructorPattern, ScPattern, ScPatternArgumentList}
import org.jetbrains.plugins.scala.lang.psi.api.statements.ScFunction
import org.jetbrains.plugins.scala.lang.psi.api.toplevel.typedef.{ScClass, ScObject}
import org.jetbrains.plugins.scala.lang.psi.types._
import org.jetbrains.plugins.scala.lang.psi.types.api.UndefinedType
import org.jetbrains.plugins.scala.lang.psi.types.recursiveUpdate.ScSubstitutor
import org.jetbrains.plugins.scala.lang.psi.types.result._
import org.jetbrains.plugins.scala.project.ProjectContext

import java.awt.Color
import scala.collection.mutable.ArrayBuffer

class ScalaPatternParameterInfoHandler extends ScalaParameterInfoHandler[ScPatternArgumentList, Any, ScPattern] {
  override def getArgListStopSearchClasses: java.util.Set[? <: Class[?]] = {
    java.util.Collections.singleton(classOf[PsiMethod]) //todo: ?
  }

  override def getActualParameterDelimiterType: IElementType = ScalaTokenTypes.tCOMMA

  override def getActualParameters(patternArgumentList: ScPatternArgumentList): Array[ScPattern] = patternArgumentList.patterns.toArray

  override def getArgumentListClass: Class[ScPatternArgumentList] = classOf[ScPatternArgumentList]

  override def getActualParametersRBraceType: IElementType = ScalaTokenTypes.tRBRACE

  override def getArgumentListAllowedParentClasses: java.util.Set[Class[?]] = {
    val set = new java.util.HashSet[Class[?]]()
    set.add(classOf[ScConstructorPattern])
    set
  }

  override def updateUI(p: Any, context: ParameterInfoUIContext): Unit = {
    if (context == null || context.getParameterOwner == null || !context.getParameterOwner.isValid) return
    context.getParameterOwner match {
      case args: ScPatternArgumentList =>
        implicit val ctx: ProjectContext = args
        implicit val tpc: TypePresentationContext = TypePresentationContext(args)
        implicit val elementContext: Context = Context(args)

        val color: Color = context.getDefaultParameterColor
        val hoverIndex = context.getCurrentParameterIndex
        val buffer: StringBuilder = new StringBuilder("")
        p match {
          //todo: join this match statement with same in FunctionParameterHandler to fix code duplicate.
          case (sign: PhysicalMethodSignature, _: Int) =>
            //i  can be -1 (it's update method)
            val method = sign.method

            val subst = sign.substitutor
            val returnType = method match {
              case function: ScFunction => subst(function.returnType.getOrAny)
              case method: PsiMethod => subst(method.getReturnType.toScType())
            }
            val argCount = args.getArgsCount + (if (args.missedLastExpr) 1 else 0)
            val matches = ExtractorMatch.extractorMatches(returnType, args, method.asInstanceOf[ScFunction])
            if (matches.isEmpty) {
              buffer.append(ScalaBundle.message("parameter.info.not.matchable"))
            } else {
              val extractorMatch = matches.bestMatch(ArgPatternShape.from(args.patterns)).get

              if (extractorMatch.isEmpty) buffer.append(CodeInsightBundle.message("parameter.info.no.parameters"))
              else {
                val params =
                  extractorMatch.productTypes.map(_ -> false) ++
                    extractorMatch.sequenceTypeOption.map(_ -> true)

                buffer.append(params.zipWithIndex.map {
                  case ((param, isSeq), i) =>
                    val sb = new StringBuilder()
                    sb.append(param.presentableText)

                    if (isSeq) sb.append("*")

                    val isBold =
                      if (i == hoverIndex || (isSeq && i <= hoverIndex)) true
                      else {
                        //todo: check type
                        false
                      }
                    val paramTypeText = sb.toString()
                    val paramText = paramTextFor(sign, i, paramTypeText)

                    if (isBold) "<b>" + paramText + "</b>" else paramText
                }.mkString(", "))
              }
            }
          case _ =>
        }
        val isGrey = buffer.indexOf("<g>")
        if (isGrey != -1) buffer.replace(isGrey, isGrey + 3, "")
        val startOffset = buffer.indexOf("<b>")
        if (startOffset != -1) buffer.replace(startOffset, startOffset + 3, "")

        val endOffset = buffer.indexOf("</b>")
        if (endOffset != -1) buffer.replace(endOffset, endOffset + 4, "")

        if (buffer.toString != "")
          context.setupUIComponentPresentation(buffer.toString(), startOffset, endOffset, false, false, false, color)
        else
          context.setUIComponentEnabled(false)
      case _ =>
    }
  }

  /**
   * @return 'paramName: ParamType' if `sign` is a synthetic unapply method; otherwise 'ParamType'
   */
  private def paramTextFor(sign: PhysicalMethodSignature, o: Int, paramTypeText: String): String = {
    if (sign.method.name == "unapply") {
      sign.method match {
        case fun: ScFunction if fun.parameters.headOption.exists(_.name == "x$0") =>
          val companionClass: Option[ScClass] = Option(fun.containingClass) match {
            case Some(x: ScObject) => ScalaPsiUtil.getCompanionModule(x) match {
              case Some(x: ScClass) => Some(x)
              case _ => None
            }
            case _ => None
          }

          companionClass match {
            case Some(cls) => ScalaPsiUtil.nthConstructorParam(cls, o) match {
              case Some(param) =>
                if (param.isRepeatedParameter) {
                  paramTypeText // Not handled yet.
                } else {
                  param.name + ": " + paramTypeText // SCL-3006
                }
              case None => paramTypeText
            }
            case None => paramTypeText
          }
        case fun: ScFunction =>
          // Look for a corresponding apply method beside the unapply method.
          // TODO also check types correspond, allowing for overloading
          val applyParam: Option[PsiParameter] = ScalaPsiUtil.getApplyMethods(fun.containingClass) match {
            case Seq(sig) => sig.method.parameters.lift(o)
            case _ => None
          }
          applyParam match {
            case Some(param) => param.getName + ": " + paramTypeText
            case None => paramTypeText
          }
        case _ =>
          paramTypeText
      }
    } else paramTypeText
  }

  override protected def findCall(context: ParameterInfoContext): ScPatternArgumentList = {
    val (file, offset) = (context.getFile, context.getOffset)
    val element = file.findElementAt(offset)
    if (element == null) return null

    implicit val project: ProjectContext = file.projectContext
    val args: ScPatternArgumentList = PsiTreeUtil.getParentOfType(element, getArgumentListClass)
    if (args != null) {
      implicit val elementContext: Context = Context(args)

      context match {
        case context: CreateParameterInfoContext =>
          args.getParent match {
            case constr: ScConstructorPattern =>
              val ref: ScStableCodeReference = constr.ref
              val res: ArrayBuffer[Object] = new ArrayBuffer[Object]
              if (ref != null) {
                val variants = ref.multiResolveScala(false)
                for (r <- variants) {
                  r.element match {
                    case fun: ScFunction if fun.parameters.nonEmpty =>
                      val substitutor = r.substitutor
                      val typeParameters = fun.typeParameters
                      val subst = if (typeParameters.isEmpty || constr.typeArgList.nonEmpty) substitutor
                      else {
                        val undefSubst = ScSubstitutor.bind(typeParameters)(UndefinedType(_))

                        val maybeSubstitutor = for {
                          case Typeable(parameterType) <- fun.parameters.headOption
                          substituted = undefSubst(parameterType)
                          expectedType <- constr.expectedType

                          substitutor <- substituted.conformanceSubstitutor(expectedType)
                        } yield substitutor

                        maybeSubstitutor.fold(substitutor) {
                          _.followed(substitutor)
                        }
                      }
                      res += ((new PhysicalMethodSignature(fun, subst), 0))
                    case _ =>
                  }
                }
              }
              context.setItemsToShow(res.toArray)
            case _ =>
          }
        case context: UpdateParameterInfoContext =>
          var el = element
          while (el.getParent != args) el = el.getParent
          var index = 1
          for (pattern <- args.patterns if pattern != el) index += 1
          context.setCurrentParameter(index)
          context.setHighlightedParameter(el)
        case _ =>
      }
    }
    args
  }
}
