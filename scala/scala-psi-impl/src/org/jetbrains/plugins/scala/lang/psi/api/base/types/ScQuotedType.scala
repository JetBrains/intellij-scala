package org.jetbrains.plugins.scala.lang.psi.api.base.types

import org.jetbrains.plugins.scala.lang.psi.ScDeclarationSequenceHolder
import org.jetbrains.plugins.scala.lang.psi.api.expr.{ScExpression, ScQuoted}
import org.jetbrains.plugins.scala.lang.psi.api.statements.ScTypeAliasDeclaration

/** A quoted type
 *
 * val expr = '[ Int ]
 *            |------|
 *           QuotedType
 */
trait ScQuotedType extends ScExpression with ScQuoted with ScDeclarationSequenceHolder {
  def typeDeclarations: Seq[ScTypeAliasDeclaration] = findChildren[ScTypeAliasDeclaration]
}
