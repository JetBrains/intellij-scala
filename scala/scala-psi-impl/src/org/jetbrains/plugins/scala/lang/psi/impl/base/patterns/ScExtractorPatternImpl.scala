package org.jetbrains.plugins.scala.lang.psi.impl.base.patterns

import com.intellij.lang.ASTNode
import org.jetbrains.plugins.scala.lang.psi.ScalaPsiBundle
import org.jetbrains.plugins.scala.lang.psi.api.base.patterns.ScExtractorPattern
import org.jetbrains.plugins.scala.lang.psi.impl.ScalaPsiElementImpl
import org.jetbrains.plugins.scala.lang.psi.types.ScType
import org.jetbrains.plugins.scala.lang.psi.types.api.StdTypes
import org.jetbrains.plugins.scala.lang.psi.types.result.{Failure, TypeResult}

abstract class ScExtractorPatternImpl(node: ASTNode) extends ScalaPsiElementImpl(node) with ScPatternImpl with ScExtractorPattern {
  // the parameter is ignored, patterns are typed against the expected type derived from the scrutinee, see `ScPattern.expectedType`
  override def `type`(expectedType: Option[ScType]): TypeResult =
    targetFor(this.expectedType).flatMap(_.matchedType) match {
      case Some(tpe) => Right(tpe)
      case None      => Failure(ScalaPsiBundle.message("cannot.resolve.unknown.symbol"))
    }

  override def isIrrefutableForImpl(scrutineeType: ScType, deep: Boolean): Boolean = {
    val target = targetFor(Some(scrutineeType))

    def subpatternsMatch = target.flatMap(_.argPatternsMapping).forall { mapping =>
      subpatterns.forall { p =>
        val x = mapping.typeOfArg(p).getOrElse(StdTypes.instance.Any)
        p.isIrrefutableFor(x, deep)
      }
    }

    target.exists(_.isIrrefutable) &&
      (!deep || subpatternsMatch)
  }
}
