package org.jetbrains.plugins.scala.lang.parser.parsing.types

import org.jetbrains.plugins.scala.lang.lexer.ScalaTokenTypes
import org.jetbrains.plugins.scala.lang.parser.{ScalaParserBundle, ScalaPsiBuilderExt}
import org.jetbrains.plugins.scala.lang.parser.parsing.builder.ScalaPsiBuilder

object RefineStatSeq {
  def apply(indented: Boolean)(implicit builder: ScalaPsiBuilder): Unit = {
    def atEnd: Boolean = builder.getTokenType match {
      case ScalaTokenTypes.tRBRACE | null => true
      case ScalaTokenTypes.tRSQBRACKET | ScalaTokenTypes.tRPARENTHESIS | ScalaTokenTypes.tCOMMA => indented
      case _ => indented && builder.isOutdentHere
    }

    while (!atEnd) {
      if (builder.getTokenType == ScalaTokenTypes.tSEMICOLON) {
        builder.advanceLexer()
      } else if (!RefineStat()) {
        builder.error(ScalaParserBundle.message("wrong.top.statement.declaration"))
        return
      } else if (!atEnd && builder.getTokenType != ScalaTokenTypes.tSEMICOLON && !builder.newlineBeforeCurrentToken) {
        builder.error(ScalaParserBundle.message("semi.expected"))
      }
    }
  }
}
