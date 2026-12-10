package org.jetbrains.plugins.scala.lang.psi.api.base
package patterns

import org.jetbrains.plugins.scala.lang.psi.api.expr.{ScReferenceExpression, ScThisReference}

trait ScStableReferencePattern extends ScPattern {
  def referenceExpression: Option[ScReferenceExpression | ScThisReference] =
    findChild[ScReferenceExpression].orElse(findChild[ScThisReference])
}

object ScStableReferencePattern {

  def unapply(pattern: ScStableReferencePattern): Option[ScReferenceExpression | ScThisReference] =
    pattern.referenceExpression
}
