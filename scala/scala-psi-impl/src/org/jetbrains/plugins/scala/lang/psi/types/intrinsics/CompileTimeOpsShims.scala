package org.jetbrains.plugins.scala.lang.psi.types.intrinsics

import com.intellij.openapi.module.ModuleUtilCore
import com.intellij.openapi.project.Project
import com.intellij.psi.{PsiClass, PsiNamedElement, PsiTypeParameter}
import org.jetbrains.plugins.scala.{LatestScalaVersions, ScalaVersion}
import org.jetbrains.plugins.scala.extensions.ObjectExt
import org.jetbrains.plugins.scala.lang.psi.api.statements.params.{ScClassParameter, ScParameter}
import org.jetbrains.plugins.scala.lang.psi.api.statements.{ScTypeAlias, ScTypeAliasDefinition}
import org.jetbrains.plugins.scala.lang.psi.types.api.designator.{DesignatorOwner, ScDesignatorType, ScProjectionType, ScThisType}
import org.jetbrains.plugins.scala.lang.psi.types.api.{JavaArrayType, ParameterizedType, StdType, TypeParameterType, UndefinedType}
import org.jetbrains.plugins.scala.lang.psi.types.{AliasType, Context, ScAbstractType, ScAndType, ScCompoundType, ScExistentialType, ScLiteralType, ScMatchType, ScOrType, ScType}
import org.jetbrains.plugins.scala.project.{ModuleExt, ScalaLanguageLevel}
import org.jetbrains.plugins.scala.util.UnloadableThreadLocal

import java.util.regex.PatternSyntaxException
import scala.annotation.{switch, tailrec}

/** @see [[scala.compiletime.ops]] */
private object CompileTimeOpsIntrinsics {
  def stringOp(operator: String, operands: Seq[ScType])(implicit project: Project): Option[ScLiteralType] = operands match {
    case Seq(StringValue(l), StringValue(r)) => (operator: @switch) match {
      case "+" => Some(StringValue(l + r))
      case "Matches" =>
        //TODO: Ideally we need to cache compiled regular expressions for performance reasons (probably some bounded cache would do)"
        // But at this moment it's not clear how much `scala.compiletime.ops.string.Matches` will be used in practice
        // and whether it's worth caching, so for now leave it as is
        try Some(BooleanValue(l.matches(r))) catch {
          case _: PatternSyntaxException =>
            None
        }
      case _ => None
    }
    case Seq(StringValue(l), IntValue(r)) => (operator: @switch) match {
      case "CharAt" =>
        if (0 <= r && r < l.length) Some(CharValue(l.charAt(r)))
        else None
      case _ => None
    }
    case Seq(StringValue(s), IntValue(x), IntValue(y)) => (operator: @switch) match {
      case "Substring" =>
        if (0 <= x && x <= y && y <= s.length)
          Some(StringValue(s.substring(x, y)))
        else None
      case _ => None
    }
    case Seq(StringValue(v)) => (operator: @switch) match {
      case "Length" => Some(IntValue(v.length))
      case _ => None
    }
    case _ => None
  }

  def intOp(operator: String, operands: Seq[ScType])(implicit project: Project): Option[ScLiteralType] = operands match {
    case Seq(IntValue(i)) => (operator: @switch) match {
      case "S" => Some(IntValue(i + 1))
      case "Abs" => Some(IntValue(i.abs))
      case "Negate" => Some(IntValue(-i))
      case "NumberOfLeadingZeros" => Some(IntValue(java.lang.Integer.numberOfLeadingZeros(i)))

      case "ToLong" => Some(LongValue(i.toLong))
      case "ToFloat" => Some(FloatValue(i.toFloat))
      case "ToDouble" => Some(DoubleValue(i.toDouble))
      case "ToString" => Some(StringValue(i.toString)) //NOTE: deprecated since 3.2.0
      case _ => None
    }
    case Seq(IntValue(l), IntValue(r)) => (operator: @switch) match {
      case "+" => Some(IntValue(l + r))
      case "-" => Some(IntValue(l - r))
      case "*" => Some(IntValue(l * r))
      case "/" => Some(IntValue(l / r))
      case "%" => Some(IntValue(l % r))
      case "<<" => Some(IntValue(l << r))
      case ">>" => Some(IntValue(l >> r))
      case ">>>" => Some(IntValue(l >>> r))
      case "^" => Some(IntValue(l ^ r))

      case "<" => Some(BooleanValue(l < r))
      case ">" => Some(BooleanValue(l > r))
      case ">=" => Some(BooleanValue(l >= r))
      case "<=" => Some(BooleanValue(l <= r))

      case "BitwiseAnd" => Some(IntValue(l & r))
      case "BitwiseOr" => Some(IntValue(l | r))
      case "Min" => Some(IntValue(l.min(r)))
      case "Max" => Some(IntValue(l.max(r)))
      case _ => None
    }
    case _ => None
  }

  def longOp(operator: String, operands: Seq[ScType])(implicit project: Project): Option[ScLiteralType] = operands match {
    case Seq(LongValue(v)) => (operator: @switch) match {
      case "S" => Some(LongValue(v + 1))
      case "Abs" => Some(LongValue(v.abs))
      case "Negate" => Some(LongValue(-v))
      case "NumberOfLeadingZeros" => Some(IntValue(java.lang.Long.numberOfLeadingZeros(v)))

      case "ToInt" => Some(IntValue(v.toInt))
      case "ToFloat" => Some(FloatValue(v.toFloat))
      case "ToDouble" => Some(DoubleValue(v.toDouble))
      case _ => None
    }
    case Seq(LongValue(l), LongValue(r)) => (operator: @switch) match {
      case "+" => Some(LongValue(l + r))
      case "-" => Some(LongValue(l - r))
      case "*" => Some(LongValue(l * r))
      case "/" => Some(LongValue(l / r))
      case "%" => Some(LongValue(l % r))
      case "<<" => Some(LongValue(l << r))
      case ">>" => Some(LongValue(l >> r))
      case ">>>" => Some(LongValue(l >>> r))
      case "^" => Some(LongValue(l ^ r))

      case "<" => Some(BooleanValue(l < r))
      case ">" => Some(BooleanValue(l > r))
      case ">=" => Some(BooleanValue(l >= r))
      case "<=" => Some(BooleanValue(l <= r))

      case "BitwiseAnd" => Some(LongValue(l & r))
      case "BitwiseOr" => Some(LongValue(l | r))
      case "Min" => Some(LongValue(l.min(r)))
      case "Max" => Some(LongValue(l.max(r)))
      case _ => None
    }
    case _ => None
  }

  def floatOp(operator: String, operands: Seq[ScType])(implicit project: Project): Option[ScLiteralType] = operands match {
    case Seq(FloatValue(v)) => (operator: @switch) match {
      case "Abs" => Some(FloatValue(v.abs))
      case "Negate" => Some(FloatValue(-v))

      case "ToInt" => Some(IntValue(v.toInt))
      case "ToLong" => Some(LongValue(v.toLong))
      case "ToDouble" => Some(DoubleValue(v.toDouble))

      case _ => None
    }
    case Seq(FloatValue(l), FloatValue(r)) => (operator: @switch) match {
      case "+" => Some(FloatValue(l + r))
      case "-" => Some(FloatValue(l - r))
      case "*" => Some(FloatValue(l * r))
      case "/" => Some(FloatValue(l / r))
      case "%" => Some(FloatValue(l % r))

      case "<" => Some(BooleanValue(l < r))
      case ">" => Some(BooleanValue(l > r))
      case ">=" => Some(BooleanValue(l >= r))
      case "<=" => Some(BooleanValue(l <= r))

      case "Min" => Some(FloatValue(l.min(r)))
      case "Max" => Some(FloatValue(l.max(r)))
      case _ => None
    }
    case _ => None
  }

  def doubleOp(operator: String, operands: Seq[ScType])(implicit project: Project): Option[ScLiteralType] = operands match {
    case Seq(DoubleValue(v)) => (operator: @switch) match {
      case "Abs" => Some(DoubleValue(v.abs))
      case "Negate" => Some(DoubleValue(-v))

      case "ToInt" => Some(IntValue(v.toInt))
      case "ToLong" => Some(LongValue(v.toLong))
      case "ToFloat" => Some(FloatValue(v.toFloat))

      case _ => None
    }
    case Seq(DoubleValue(l), DoubleValue(r)) => (operator: @switch) match {
      case "+" => Some(DoubleValue(l + r))
      case "-" => Some(DoubleValue(l - r))
      case "*" => Some(DoubleValue(l * r))
      case "/" => Some(DoubleValue(l / r))
      case "%" => Some(DoubleValue(l % r))

      case "<" => Some(BooleanValue(l < r))
      case ">" => Some(BooleanValue(l > r))
      case ">=" => Some(BooleanValue(l >= r))
      case "<=" => Some(BooleanValue(l <= r))

      case "Min" => Some(DoubleValue(l.min(r)))
      case "Max" => Some(DoubleValue(l.max(r)))
      case _ => None
    }
    case _ => None
  }

  def booleanOp(operator: String, operands: Seq[ScType])(implicit project: Project): Option[ScLiteralType] = operands match {
    case Seq(BooleanValue(b)) => (operator: @switch) match {
      case "!" => Some(BooleanValue(!b))
      case _ => None
    }
    case Seq(BooleanValue(l), BooleanValue(r)) => (operator: @switch) match {
      case "^" => Some(BooleanValue(l ^ r))
      case "&&" => Some(BooleanValue(l && r))
      case "||" => Some(BooleanValue(l || r))
      case _ => None
    }
    case _ => None
  }

  def anyOp(operator: ScTypeAlias, operands: Seq[ScType])(implicit project: Project, context: Context): Option[ScLiteralType] = operands match {
    case Seq(AnyValue(l), AnyValue(r)) => (operator.name: @switch) match {
      case "==" => Some(BooleanValue(l == r))
      case "!=" => Some(BooleanValue(l != r))
      case _ => None
    }
    case Seq(operand) =>
      (operator.name: @switch) match {
        case "IsConst" =>
          IsConst(operand, operator).map(BooleanValue(_))
        case "ToString" =>
          operand match {
            case AnyValue(value) =>
              Some(StringValue(value.toString))
            case _ => None
          }
        case _ => None
      }
    case _ => None
  }

  /**
   * Whether a type is a constant, see `TypeEval.isConst` in the Scala 3 compiler (SCL-26678):
   *  - `Some(true)` for a literal type
   *  - `Some(false)` for a concrete type that is not a literal type
   *  - `None` when that is not known yet, so `IsConst` stays unevaluated
   *
   * An abstract type, a class type parameter, an application of an abstract type constructor, an opaque type
   * or a stuck match type may still become a literal type. Since 3.3.10, 3.9.1 and 3.10.0, the compiler
   * leaves them undecided ([[https://github.com/scala/scala3/pull/26685 scala/scala3#26685]]).
   * Before that, it only did that for a type parameter or a parameter of a method, and answered `false` for the others.
   */
  private[intrinsics] object IsConst {
    def apply(operand: ScType, operator: ScTypeAlias)(implicit context: Context): Option[Boolean] = operand match {
      case _: ScLiteralType => Some(true)
      // A type that is still being inferred must not be decided (or reduced) prematurely
      case _ if operand.subtypeExists(_.is[UndefinedType, ScAbstractType]) => None
      case _ =>
        // The operator comes from the Scala library of the module in which it is used (the module is only found for the file)
        val module          = Option(operator.getContainingFile).flatMap(file => Option(ModuleUtilCore.findModuleForPsiElement(file)))
        val compilerVersion = module.flatMap(_.scalaMinorVersion)
        isConst(operand, isUndecidedUntilConcrete = compilerVersion.forall(isUndecidedUntilConcreteIn))
    }

    private val Scala_3_3_10_RC1 = LatestScalaVersions.Scala_3_3.withMinor("10-RC1")
    private val Scala_3_9_1_RC1  = LatestScalaVersions.Scala_3_9.withMinor("1-RC1")

    def isUndecidedUntilConcreteIn(compilerVersion: ScalaVersion): Boolean =
      compilerVersion.languageLevel match {
        case ScalaLanguageLevel.Scala_3_3 => compilerVersion >= Scala_3_3_10_RC1
        case ScalaLanguageLevel.Scala_3_9 => compilerVersion >= Scala_3_9_1_RC1
        case languageLevel                => languageLevel >= ScalaLanguageLevel.Scala_3_10
      }

    private def isConst(tpe: ScType, isUndecidedUntilConcrete: Boolean)(implicit context: Context): Option[Boolean] =
      normalize(tpe) match {
        case _: ScLiteralType => Some(true)
        // An operation that is not evaluated (yet) is a constant if all of its operands are
        case ParameterizedType(ScProjectionType.withActual(alias: ScTypeAlias, _), operands) if isCompileTimeOp(alias) =>
          val results = operands.map(isConst(_, isUndecidedUntilConcrete))
          if (results.forall(_.isDefined)) Some(results.forall(_.contains(true))) else None
        case tpe if isConcrete(tpe)                              => Some(false)
        case tpe if isUndecidedUntilConcrete || isParameter(tpe) => None
        // Its reduction was skipped, see `reduce`
        case _: ScMatchType if isReducing.value => None
        // The alias cannot be resolved, e.g. while it is being defined
        case AliasType(_: ScTypeAliasDefinition, Left(_), _, _) => None
        case _                                                  => Some(false)
      }

    /** @see `MatchTypes.isConcrete` in the Scala 3 compiler */
    private def isConcrete(tpe: ScType)(implicit context: Context): Boolean = normalize(tpe) match {
      case _: StdType | _: ScLiteralType | _: ScThisType | _: JavaArrayType => true
      case ScDesignatorType(element) if isClass(element)                    => true
      case ScProjectionType.withActual(element, _) if isClass(element)      => true
      case ParameterizedType(designator, _)                                 => isConcrete(designator)
      case ScCompoundType(components, _, _)                                 => components.forall(isConcrete)
      case ScAndType(lhs, rhs)                                              => isConcrete(lhs) && isConcrete(rhs)
      case ScOrType(lhs, rhs)                                               => isConcrete(lhs) && isConcrete(rhs)
      case ScExistentialType(quantified, _)                                 => isConcrete(quantified)
      case _                                                                => false
    }

    /** A type parameter (not of a class, which is a type member for the compiler), or the singleton type of a parameter */
    private def isParameter(tpe: ScType): Boolean = tpe match {
      case TypeParameterType(typeParameter) => !typeParameter.psiTypeParameter.getOwner.is[PsiClass]
      case DesignatorOwner(element)         => element.is[ScParameter] && !element.is[ScClassParameter]
      case _                                => false
    }

    /** Follows type aliases and singleton types of values, and reduces match types, as far as that is possible */
    @tailrec
    private def normalize(tpe: ScType, visited: Set[ScType] = Set.empty)(implicit context: Context): ScType = tpe match {
      case _ if visited.contains(tpe) => tpe
      case matchType: ScMatchType =>
        reduce(matchType) match {
          case Some(reduced) => normalize(reduced, visited + tpe)
          case None          => tpe
        }
      case AliasType(_: ScTypeAliasDefinition, Right(aliased), _, false) => normalize(aliased, visited + tpe)
      case ValueSingleton(underlying)                                    => normalize(underlying, visited + tpe)
      case _                                                             => tpe
    }

    private val isReducing = new UnloadableThreadLocal[Boolean](false)

    /**
     * Reducing a match type can evaluate another `IsConst`, whose operand is then not reduced:
     * otherwise, that would not terminate for a diverging match type, as the nested reduction starts from scratch.
     */
    private def reduce(matchType: ScMatchType): Option[ScType] =
      if (isReducing.value) None
      else isReducing.withValue(true)(matchType.reduce.toOption)

    /** The type of the value of `x.type`, which is not known for a parameter (its argument may be substituted later) */
    private object ValueSingleton {
      def unapply(tpe: DesignatorOwner): Option[ScType] =
        if (isParameter(tpe)) None else tpe.designatorSingletonType
    }

    private def isClass(element: PsiNamedElement): Boolean =
      element.is[PsiClass] && !element.is[PsiTypeParameter]

    private def isCompileTimeOp(alias: ScTypeAlias): Boolean =
      Option(alias.containingClass).flatMap(cls => Option(cls.qualifiedName)).exists(_.startsWith("scala.compiletime.ops."))
  }
}
