package org.jetbrains.plugins.scala.lang.parser.parsing.types

import org.jetbrains.plugins.scala.lang.lexer.ScalaTokenTypes
import org.jetbrains.plugins.scala.lang.parser.{PsiBuilderExt, ScalaElementType, ScalaPsiBuilderExt}
import org.jetbrains.plugins.scala.lang.parser.parsing.ParsingRule
import org.jetbrains.plugins.scala.lang.parser.parsing.builder.ScalaPsiBuilder
import org.jetbrains.plugins.scala.lang.parser.util.ParserUtils

import scala.annotation.tailrec

/*
 * Refinement ::= [nl] '{' Refinestat {semi RefineStat} '}'
 */
object Refinement extends ParsingRule {

  override def parse(implicit builder: ScalaPsiBuilder): Boolean =
    parseRefinements(hadOneRefinement = false)

  @tailrec
  private def parseRefinements(hadOneRefinement: Boolean)(implicit builder: ScalaPsiBuilder): Boolean = {
    builder.getTokenType match {
      case ScalaTokenTypes.tLBRACE if !builder.twoNewlinesBeforeCurrentToken =>
        val refineMarker = builder.mark()

        builder.advanceLexer() //Ate {
        builder.enableNewlines()

        ParserUtils.parseLoopUntilRBrace() {
          RefineStatSeq(indented = false)
        }
        builder.restoreNewlinesState()
        refineMarker.done(ScalaElementType.REFINEMENT)

        if (builder.isScala3) {
          parseRefinements(hadOneRefinement = true)
        } else true
      case ScalaTokenTypes.tCOLON if builder.features.`optional braces for method arguments` &&
        !builder.isOutdentHere && builder.predict(_.isIndentHere) =>
        val marker = builder.mark()
        builder.advanceLexer()
        builder.withIndentationRegion(builder.newBracelessIndentationRegionHere) {
          builder.withEnabledNewlines { RefineStatSeq(indented = true) }
        }
        marker.done(ScalaElementType.REFINEMENT)
        parseRefinements(hadOneRefinement = true)
      case _ =>
        hadOneRefinement
    }
  }
}
