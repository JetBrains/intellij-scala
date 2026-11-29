package org.jetbrains.plugins.scala.lang.psi.types.api

import com.intellij.psi.PsiTypeParameter
import org.jetbrains.plugins.scala.lang.psi.api.statements.params.ScParameter
import org.jetbrains.plugins.scala.lang.psi.types.{ConstraintSystem, ConstraintsResult, Context, LeafType, ScType, ScalaTypeVisitor}
import org.jetbrains.plugins.scala.lang.psi.types.nonvalue.NonValueType
import org.jetbrains.plugins.scala.project.ProjectContext

/**
  * Use this type if you want to resolve type parameter or implicit parameter.
  * In conformance using ConstraintSystem you can accumulate information
  * about possible generic type.
  */
trait UndefinedType extends NonValueType with LeafType {

  def typeParameter: TypeParameter

  val level: Int

  val isWrappedExistential: Boolean = false

  override implicit def projectContext: ProjectContext = typeParameter.psiTypeParameter

  override def visitType(visitor: ScalaTypeVisitor): Unit = visitor.visitUndefinedType(this)

  override def inferValueType: TypeParameterType = TypeParameterType(typeParameter)

  def dependentParameterType: Option[ValueType] = None

  override def equivInner(`type`: ScType, constraints: ConstraintSystem, falseUndef: Boolean)(implicit context: Context): ConstraintsResult =
    if (falseUndef) ConstraintsResult.Left
    else
      `type` match {
        case _ if falseUndef                                   => constraints
        case that: UndefinedType                               => UndefinedType.equated(this, that, constraints)
        case that =>
          constraints.withLower(typeParameter, that).withUpper(typeParameter, that)
      }
}

object UndefinedType {

  /**
   * The level of the undefined types of the uninstantiated type parameters of the polymorphic type being converted,
   * while the receiver of an extension method or the parameter of an implicit conversion is matched against it,
   * see `ImplicitCollector`, e.g. `T` of `[T] Entry[T, T]`, the type of `fresh` in `fresh.accept(42)`.
   *
   * The Scala 3 compiler leaves such a type parameter uninstantiated, if it occurs non-variantly in the converted type
   * (see `interpolateTypeVars` in dotty's `Inferencing`), so that the receiver may constrain it as any other
   * type variable, e.g. `T >: String` for `fresh.accept(42)` with `def fresh[T]: Entry[T, T]` and
   * `extension [V](entry: Entry[String, V]) def accept(value: V): V`.
   *
   * It is the outermost level, below those of the type parameters of the candidate (1, see
   * `ScalaPsiUtil.undefineMethodTypeParams`) and of its given instance (0), so that their relations to these
   * type parameters are recorded on them, see [[equated]], e.g. `S >: T <: T` for `State[T, T]` matched against
   * the receiver `State[S, A]` of an extension method.
   */
  val ConvertedTypeLevel: Int = -1

  /**
   * The constraints, which equate the undefined types `first` and `second`.
   *
   * The constraints never relate two undefined types of the same level. Otherwise the relation is recorded on
   * the one of the higher level, so that its bounds refer to the one of the lower level, which is inferred later
   * or elsewhere, e.g. a type parameter of the candidate of an implicit search, which refers to an open type parameter
   * of the converted type, see [[ConvertedTypeLevel]].
   */
  private[types] def equated(first: UndefinedType, second: UndefinedType, constraints: ConstraintSystem)
                            (implicit context: Context): ConstraintSystem =
    if (first.level == second.level) constraints
    else {
      val (inner, outer) = if (first.level > second.level) (first, second) else (second, first)
      constraints.withLower(inner.typeParameter, outer).withUpper(inner.typeParameter, outer)
    }

  /**
   * The constraints, which make the undefined type `sub` a subtype of the undefined type `sup`, recorded on the one
   * of the higher level, see [[equated]].
   */
  private[types] def subtype(sub: UndefinedType, sup: UndefinedType, constraints: ConstraintSystem)
                            (implicit context: Context): ConstraintSystem =
    if (sub.level == sup.level)     constraints
    else if (sub.level > sup.level) constraints.withUpper(sub.typeParameter, sup)
    else                            constraints.withLower(sup.typeParameter, sub)

  //todo undefined type should store only typeParamId
  private case class FromTypeParameter(override val typeParameter: TypeParameter, override val level: Int = 0) extends UndefinedType

  private case class WrappedExistential(
    override val typeParameter: TypeParameter,
    override val level:         Int = 0
  ) extends UndefinedType {
    override val isWrappedExistential: Boolean = true
  }

  private case class FromParameter(p: ScParameter, original: ValueType) extends UndefinedType {
    override implicit def projectContext: ProjectContext = p.projectContext

    override val level: Int = 0

    override val typeParameter: TypeParameter = TypeParameter.light(s"`${p.name}.type`", Seq.empty, Nothing, Any)

    override def dependentParameterType: Option[ValueType] = Some(original)
  }

  def unapply(arg: UndefinedType): Option[(TypeParameter, Int)] = Some(arg.typeParameter, arg.level)

  def apply(typeParameter: TypeParameter, level: Int = 0): UndefinedType = FromTypeParameter(typeParameter, level)

  def wrapExistential(typeParameter: TypeParameter): UndefinedType = WrappedExistential(typeParameter)

  def apply(psiTypeParameter: PsiTypeParameter): UndefinedType =
    FromTypeParameter(TypeParameter(psiTypeParameter))

  def apply(psiTypeParameter: PsiTypeParameter, level: Int): UndefinedType =
    FromTypeParameter(TypeParameter(psiTypeParameter), level)

  def apply(typeParameterType: TypeParameterType): UndefinedType =
    FromTypeParameter(typeParameterType.typeParameter)

  def apply(parameter: ScParameter, original: ValueType): UndefinedType =
    FromParameter(parameter, original)

  def revertDependentTypes(tp: ScType): ScType = tp.updateLeaves {
    case FromParameter(_, original) => original
  }
}
