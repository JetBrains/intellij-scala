package org.jetbrains.plugins.scala.lang.parser.parsing.expressions

import com.intellij.lang.PsiBuilder
import com.intellij.psi.tree.IElementType
import org.jetbrains.plugins.scala.lang.lexer.ScalaTokenType.ImplicitFunctionArrow
import org.jetbrains.plugins.scala.lang.lexer.ScalaTokenTypes.{tFUNTYPE, tLSQBRACKET}
import org.jetbrains.plugins.scala.lang.lexer.{ScalaTokenType, ScalaTokenTypes}
import org.jetbrains.plugins.scala.lang.parser.ScalaElementType.{ARG_EXPRS, FUNCTION_EXPR, POLY_FUNCTION_EXPR}
import org.jetbrains.plugins.scala.lang.parser.parsing.ParsingRule
import org.jetbrains.plugins.scala.lang.parser.parsing.builder.ScalaPsiBuilder
import org.jetbrains.plugins.scala.lang.parser.parsing.params.TypeParamClause
import org.jetbrains.plugins.scala.lang.parser.parsing.patterns.{CaseClausesWithoutBraces, ExprCaseClause}
import org.jetbrains.plugins.scala.lang.parser.util.InBracelessScala3
import org.jetbrains.plugins.scala.lang.parser.{ErrMsg, PsiBuilderExt, ScCodeBlockElementType, ScalaElementType, ScalaPsiBuilderExt}
import org.jetbrains.plugins.scala.project.ScalaLanguageLevel

/**
 * Scala 3: {{{
 * ColonArgument  ::= colon {LambdaStart}
 *                    indent (CaseClauses | Block) outdent
 *                  | colon LambdaStart {LambdaStart} Expr ENDlambda
 *                  | colon ExprCaseClause
 *
 * LambdaStart    ::= FunParams ('=>' | '?=>')
 *                  | HkTypeParamClause '=>'
 * }}}
 * A single-line lambda ends at the next newline outside nested delimiters.
 */
object ColonArgument {

  def apply(needArgNode: Boolean)(implicit builder: ScalaPsiBuilder): Boolean =
    builder.getTokenType match {
      case InBracelessScala3(ScalaTokenTypes.tCOLON) if builder.features.`optional braces for method arguments` &&
        builder.findPreviousNewLine.isEmpty =>
        val argMarker = builder.mark()
        val blockExprMarker = builder.mark()
        // The experimental syntax in 3.8 and 3.9 allowed nesting.
        val nestedLambdaForbidden = builder.isInSingleLineLambda && builder.features.languageLevel >= ScalaLanguageLevel.Scala_3_10
        builder.advanceLexer() // ate ':'

        val startsLambda = isLambdaStart
        val parsed = if (startsLambda) {
          val nodeType =
            if (builder.getTokenType == tLSQBRACKET) POLY_FUNCTION_EXPR
            else FUNCTION_EXPR
          !nestedLambdaForbidden && parseFunctionExpression(nodeType)
        } else if (builder.features.relaxedLambdaSyntaxEnabled && startsCaseClause && !builder.hasPrecedingIndentation) {
          // Unlike ordinary lambdas, a single case is unambiguous even inside parentheses or another lambda.
          builder.build(ScalaElementType.CASE_CLAUSES) { parseSingleLine(ExprCaseClause) }
        } else !nestedLambdaForbidden && builder.isIndentHere && parseCaseClausesOrBlock(needBlockNode = false)

        if (parsed) {
          blockExprMarker.done(ScCodeBlockElementType.BlockExpression)

          if (needArgNode) argMarker.done(ARG_EXPRS)
          else argMarker.drop()
        }
        else {
          blockExprMarker.drop()
          argMarker.rollbackTo()
          if (nestedLambdaForbidden && startsLambda) builder.error(ErrMsg("nested.single.line.lambda"))
        }

        parsed
      case _ =>
        false
    }

  private def startsCaseClause(implicit builder: ScalaPsiBuilder): Boolean =
    builder.getTokenType == ScalaTokenTypes.kCASE &&
      !builder.lookAhead(1, ScalaTokenType.ClassKeyword) && !builder.lookAhead(1, ScalaTokenType.ObjectKeyword)

  private def parseSingleLine(rule: ParsingRule)(implicit builder: ScalaPsiBuilder): Boolean =
    builder.withSingleLineLambda {
      val parsed = rule()
      if (parsed && !builder.eof()) builder.error(ErrMsg("end.of.single.line.lambda.expected"))
      parsed
    }

  /**
   * {{{ CaseClauses | Block }}}
   */
  private def parseCaseClausesOrBlock(needBlockNode: Boolean)(implicit builder: ScalaPsiBuilder): Boolean =
    builder.withIndentationRegion(builder.newBracelessIndentationRegionHere) {
      builder.withEnabledNewlines {
        if (startsCaseClause) CaseClausesWithoutBraces()
        else Block.Braceless(stopOnOutdent = true, needNode = needBlockNode)
      }
    }


  /**
   * {{{ LambdaStart (CaseClauses | Block) }}}
   */
  private def parseFunctionExpression(nodeType: ScalaElementType)
                                     (implicit builder: ScalaPsiBuilder): Boolean = {
    val indentedAfterColon = builder.isIndentHere
    if (builder.hasPrecedingIndentation && !indentedAfterColon) {
      // if there was a new line, but no indent then the following tokens do not belong to this argument
      // i.e:
      //   foo:
      //   bar   // bar is not far enough to the right
      return false
    }

    val funExprMarker = builder.mark()

    def rollback(additionalMarkersToDrop: PsiBuilder.Marker*): Boolean = {
      additionalMarkersToDrop.foreach(_.drop())
      funExprMarker.rollbackTo()
      false
    }

    def parseBlockAfterArrow(expectedArrows: IElementType*): Boolean =
      if (expectedArrows.contains(builder.getTokenType)) {
        builder.advanceLexer() // ate `=>` or `?=>`
        val parsed =
          if (indentedAfterColon || builder.isIndentHere)
            parseCaseClausesOrBlock(needBlockNode = nodeType != POLY_FUNCTION_EXPR)
          else if (builder.features.relaxedLambdaSyntaxEnabled && !builder.hasPrecedingIndentation) {
            if (isLambdaStart)
              parseFunctionExpression(if (builder.getTokenType == tLSQBRACKET) POLY_FUNCTION_EXPR else FUNCTION_EXPR)
            else if (builder.isNewlinesEnabled)
              parseSingleLine(Expr)
            else false
          } else false

        if (parsed) {
          funExprMarker.done(nodeType)
          true
        } else rollback()
      } else rollback()

    builder.withIndentationRegion(builder.newBracelessIndentationRegionHere) {
      builder.getTokenType match {
        case ScalaTokenTypes.tLPARENTHESIS =>
          if (Bindings()) parseBlockAfterArrow(tFUNTYPE, ImplicitFunctionArrow)
          else rollback()
        case ScalaTokenTypes.tLSQBRACKET =>
          if (TypeParamClause(mayHaveViewBounds = false, mayHaveContextBounds = false)) parseBlockAfterArrow(tFUNTYPE)
          else rollback()
        case ScalaTokenTypes.tIDENTIFIER | ScalaTokenTypes.tUNDER =>
          val paramMarker = parseParam()

          builder.getTokenType match {
            case ScalaTokenTypes.tFUNTYPE | ImplicitFunctionArrow =>
              completeParamClauses(paramMarker)()
              parseBlockAfterArrow(tFUNTYPE, ImplicitFunctionArrow)
            case _ => rollback(paramMarker)
          }
        case _ =>
          rollback()
      }
    }
  }

  private def isLambdaStart(implicit builder: ScalaPsiBuilder): Boolean = {
    val marker = builder.mark()
    try {
      def followingIsArrow: Boolean = builder.getTokenType match {
        case ScalaTokenTypes.tFUNTYPE | ImplicitFunctionArrow => true
        case _ => false
      }

      builder.getTokenType match {
        case ScalaTokenTypes.tIDENTIFIER if builder.isScala3 &&
          builder.lookAhead(1, ScalaTokenTypes.tIDENTIFIER) &&
          builder.getTokenText == ScalaTokenType.ErasedKeyword.toString =>
          builder.advanceLexer() // look ahead without remapping the soft keyword
          builder.getTokenType match {
            case ScalaTokenTypes.tIDENTIFIER =>
              builder.advanceLexer()
              followingIsArrow
            case _ => false
          }
        case ScalaTokenTypes.tIDENTIFIER | ScalaTokenTypes.tUNDER =>
          builder.advanceLexer()
          followingIsArrow
        case ScalaTokenTypes.tLPARENTHESIS | ScalaTokenTypes.tLSQBRACKET =>
          builder.withDisabledNewlines { builder.skipParensOrBrackets() }
          followingIsArrow
        case _ => false
      }
    } finally marker.rollbackTo()
  }
}
