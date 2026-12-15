package org.jetbrains.plugins.scala.format

import org.jetbrains.plugins.scala.lang.psi.api.base.ScInterpolatedStringLiteral
import org.jetbrains.plugins.scala.lang.psi.api.base.literals.ScStringLiteral
import org.jetbrains.plugins.scala.lang.psi.impl.base.literals.escapers.ScalaStringParser

object ScStringLiteralParser {

  def parse(literal: ScStringLiteral, checkStripMargin: Boolean): Option[Seq[StringPart]] =
    literal match {
      case _: ScInterpolatedStringLiteral =>
        InterpolatedStringParser.parse(literal, checkStripMargin)
      case _ =>
        val content = Option(literal.contentText)
        content.map { s0 =>
          val s = ScalaStringParser.unescape(s0, literal)
          Text(s) :: Nil
        }
    }
}
