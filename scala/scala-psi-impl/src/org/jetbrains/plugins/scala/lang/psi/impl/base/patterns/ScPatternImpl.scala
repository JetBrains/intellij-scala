package org.jetbrains.plugins.scala.lang.psi.impl.base.patterns

import org.jetbrains.plugins.scala.lang.psi.api.base.patterns.{Sc3TypedPattern, ScBindingPattern, ScPattern, ScQuotedPattern, ScTypedPattern}
import org.jetbrains.plugins.scala.lang.psi.api.base.types.{ScQuotedType, ScTypeVariableTypeElement}
import org.jetbrains.plugins.scala.lang.psi.api.expr.ScGenerator
import org.jetbrains.plugins.scala.lang.psi.api.toplevel.ScNamedElement
import org.jetbrains.plugins.scala.lang.psi.api.{ScalaElementVisitor, ScalaRecursiveElementVisitor}

trait ScPatternImpl extends ScPattern {

  override def bindings: Seq[ScBindingPattern] = {
    val builder = Seq.newBuilder[ScBindingPattern]

    def inner(p: ScPattern): Unit = {
      p match {
        case binding: ScBindingPattern if !binding.isWildcard =>
          builder += binding
        case _ =>
      }

      for (sub <- p.subpatterns) {
        inner(sub)
      }
    }

    inner(this)
    builder.result()
  }

  override def typeBindings: Seq[ScNamedElement] = {
    val builder = Seq.newBuilder[ScNamedElement]

    def inner(p: ScPattern): Unit = {
      p match {
        case ScQuotedPattern(quoted: ScQuotedType) =>
          builder ++= quoted.typeDeclarations
        case ScTypedPattern(te) =>
          te.accept(new ScalaRecursiveElementVisitor {
            override def visitTypeVariableTypeElement(tvar: ScTypeVariableTypeElement): Unit = {
              builder += tvar
            }
          })
        case Sc3TypedPattern(_, te) =>
          te.accept(new ScalaRecursiveElementVisitor {
            override def visitTypeVariableTypeElement(tvar: ScTypeVariableTypeElement): Unit = {
              builder += tvar
            }
          })
        case _ =>
      }

      for (sub <- p.subpatterns) {
        inner(sub)
      }
    }

    inner(this)
    builder.result()
  }

  override protected def acceptScala(visitor: ScalaElementVisitor): Unit = {
    visitor.visitPattern(this)
  }

  override def subpatterns: Seq[ScPattern] = findChildren[ScPattern]

  override def analogInDesugaredForExpr: Option[ScPattern] = {
    Some(getContext)
      .collect { case gen: ScGenerator => gen }
      .flatMap { _.forStatement }
      .flatMap { _.desugarPattern(this) }
  }
}
