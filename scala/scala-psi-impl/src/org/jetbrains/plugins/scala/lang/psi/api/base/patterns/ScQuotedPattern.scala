package org.jetbrains.plugins.scala.lang.psi.api.base.patterns

import org.jetbrains.plugins.scala.lang.psi.api.base.types.ScQuotedType
import org.jetbrains.plugins.scala.lang.psi.api.expr.ScQuotedBlock

/**
 * Example: {{{
 *   body match
 *     case '{ sum(${Varargs(args)}: _*) } =>
 *          |----------------------------|
 *                 ScQuotedPattern
 * }}}
 * @see [[org.jetbrains.plugins.scala.lang.psi.api.expr.ScSplicedPatternExpr]]
 */
trait ScQuotedPattern extends ScPattern {
  def quoted: Option[ScQuotedType | ScQuotedBlock] =
    findChild[ScQuotedType].orElse(findChild[ScQuotedBlock])
}

object ScQuotedPattern {
  def unapply(pattern: ScQuotedPattern): Option[ScQuotedType | ScQuotedBlock] = pattern.quoted
}
