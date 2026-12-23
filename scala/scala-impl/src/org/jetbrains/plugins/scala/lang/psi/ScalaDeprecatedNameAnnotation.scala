package org.jetbrains.plugins.scala.lang.psi

import org.jetbrains.plugins.scala.extensions.ObjectExt
import org.jetbrains.plugins.scala.lang.psi.api.base.literals.{ScStringLiteral, ScSymbolLiteral}
import org.jetbrains.plugins.scala.lang.psi.api.expr.{ScAssignment, ScExpression, ScMethodCall, ScReferenceExpression}
import org.jetbrains.plugins.scala.project.ScalaLanguageLevel
import org.jetbrains.plugins.scala.{LatestScalaVersions, ScalaVersion}

object ScalaDeprecatedNameAnnotation {

  /** What the `@deprecatedName` annotation of a parameter says about the names of that parameter. */
  enum Declaration {
    /**
     * The annotation gives no name, as in `@deprecatedName()` or `@deprecatedName(since = "1.0")`.
     * The compilers then warn about a named argument that uses the name of the parameter.
     */
    case NoName

    /** The old name of the parameter together with the way in which the annotation supplies it. */
    case OldName(name: String, form: Form)
  }

  /** The compilers treat this name the same as an omitted one. */
  final val NoNameText = "<none>"

  /** Which compilers take the old name from the annotation depends on how the name is written. */
  enum Form {
    /** `"old"`, or `'old` in Scala 2. */
    case Literal

    /** `Symbol("old")` or `Symbol.apply("old")`. Scala 3 only reads it since 3.3.10, 3.9.1 and 3.10.1. */
    case SymbolApplication

    /** `scala.Symbol("old")`. Only Scala 2 reads it. */
    case QualifiedSymbolApplication
  }

  /**
   * What an annotation with these arguments says, or `None` when the name is given in a way that is not understood.
   *
   * The annotation and `Symbol` are recognized by their text and not resolved,
   * because this is also called while stubs are created, where resolving causes a deadlock.
   */
  def declarationIn(arguments: Seq[ScExpression]): Option[Declaration] = arguments match {
    case Seq(firstArgument, _*) if !firstArgument.is[ScAssignment] => oldNameIn(firstArgument)
    case _ if arguments.forall(!isNamedArgument(_, "name"))        => Some(Declaration.NoName)
    case _                                                         => None
  }

  private def isNamedArgument(argument: ScExpression, name: String): Boolean = argument match {
    case assignment: ScAssignment => assignment.referenceName.contains(name)
    case _                        => false
  }

  private def oldNameIn(firstArgument: ScExpression): Option[Declaration] = firstArgument match {
    case ScSymbolLiteral(symbol) => Some(Declaration.OldName(symbol.name, Form.Literal))
    case ScStringLiteral(name)   => Some(Declaration.OldName(name, Form.Literal))
    case call: ScMethodCall      =>
      (call.getInvokedExpr, call.argumentExpressions) match {
        case (function: ScReferenceExpression, Seq(ScStringLiteral(name))) =>
          val symbol = if (function.refName == "apply") function.qualifier else Some(function)
          symbol match {
            case Some(symbol: ScReferenceExpression) if symbol.refName == "Symbol" =>
              symbol.qualifier.map(_.getText) match {
                case None                           => Some(Declaration.OldName(name, Form.SymbolApplication))
                case Some("scala" | "_root_.scala") => Some(Declaration.OldName(name, Form.QualifiedSymbolApplication))
                case _                              => None
              }
            case _ => None
          }
        case _ => None
      }
    case _ => None
  }

  private val Scala_3_3_10_RC1 = LatestScalaVersions.Scala_3_3.withMinor("10-RC1")
  private val Scala_3_9_1_RC1  = LatestScalaVersions.Scala_3_9.withMinor("1-RC1")
  private val Scala_3_10_1_RC1 = LatestScalaVersions.Scala_3_10.withMinor("1-RC1")

  /** Whether the compiler reads the old name from [[Form.SymbolApplication]]. */
  def readsSymbolApplication(compilerVersion: ScalaVersion): Boolean =
    compilerVersion.languageLevel match {
      case languageLevel if languageLevel.isScala2 => true
      case ScalaLanguageLevel.Scala_3_3            => compilerVersion >= Scala_3_3_10_RC1
      case ScalaLanguageLevel.Scala_3_9            => compilerVersion >= Scala_3_9_1_RC1
      case _                                       => compilerVersion >= Scala_3_10_1_RC1
    }
}
