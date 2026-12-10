package org.jetbrains.plugins.scala.lang.psi.types

import org.jetbrains.plugins.scala.lang.psi.api.statements.params.TypeParamIdOwner
import org.jetbrains.plugins.scala.lang.psi.types.api.{TypeParameter, UndefinedType}
import org.jetbrains.plugins.scala.lang.psi.types.recursiveUpdate.ScSubstitutor
import org.jetbrains.plugins.scala.project.ProjectContext

/**
 * The bounds of the type parameters, for which constraints were collected, checked after the constraints are solved,
 * as the compiler checks the bounds of the type arguments it infers
 */
object TypeParameterBounds {

  /**
   * `constraints` with the bounds of `typeParams`, into which `substitute` substitutes the solution of `constraints`,
   * except for the trivial bounds and those, which still refer to `typeParams` after the substitution. Such a bound
   * refers to a type parameter, which `constraints` don't constrain, e.g. `D <: Option[A]` in `[D <: Option[A], A]`
   * for an argument of type `Option[Int]`, see [[dependentBoundsHold]].
   */
  def withSubstitutedBounds(
    constraints: ConstraintSystem,
    typeParams:  Seq[TypeParameter],
    substitute:  ScType => ScType
  )(implicit context: Context): ConstraintSystem = {
    val typeParamIds = typeParams.map(_.typeParamId).toSet

    def substituted(bound: ScType): Option[ScType] =
      Option(substitute(bound)).filterNot(_.hasRecursiveTypeParameters(typeParamIds))

    typeParams.foldLeft(constraints) { (result, tp) =>
      val typeParamId = tp.typeParamId

      val withLower =
        if (tp.lowerType.isNothing) result
        else
          substituted(tp.lowerType).fold(result) { lower =>
            result.withLower(tp, lower).withTypeParamId(typeParamId)
          }

      if (tp.upperType.isAny) withLower
      else
        substituted(tp.upperType).fold(withLower) { upper =>
          withLower.withUpper(tp, upper).withTypeParamId(typeParamId)
        }
    }
  }

  /**
   * Whether the bounds of `typeParams`, which [[withSubstitutedBounds]] leaves out, hold for some instance of
   * the type parameters, which `constraints` don't constrain, e.g. `A` in `[D <: Option[A], A] (x: D)` for an argument
   * of type `Option[Int]`. These type parameters are undefined types, constrained by their own bounds. A bound of
   * a constrained type parameter is checked against `solution`: an upper bound against the lower bound of the solution
   * and a lower bound against the upper one, otherwise it holds for `Nothing` and `Any` respectively, e.g. if `D` is
   * only bounded from above. A bound of an unconstrained type parameter, which refers to the others, isn't checked.
   *
   * These bounds aren't added to the constraints instead, as the solver would then instantiate an unconstrained
   * type parameter to its own bound, e.g. `A <: AnyVal` to `AnyVal` in `[B <: Box[A], A <: AnyVal]` with an invariant
   * `Box`, and couldn't solve a bound, which refers to the type parameter itself, as it would be a cycle,
   * see `substitutionBoundsImpl` in [[ConstraintSystem]].
   *
   * @param substitute the substitution of the solution of `constraints`, as for [[withSubstitutedBounds]]
   * @param solution   the solution of `constraints` with the bounds, which [[withSubstitutedBounds]] adds
   */
  def dependentBoundsHold(
    constraints: ConstraintSystem,
    typeParams:  Seq[TypeParameter],
    substitute:  ScType => ScType,
    solution:    ConstraintSystem.SubstitutionBounds
  )(implicit
    projectContext: ProjectContext,
    context:        Context
  ): Boolean = {
    val typeParamIds = typeParams.map(_.typeParamId).toSet
    val undefine     = ScSubstitutor.bind(typeParams)(UndefinedType(_))

    // After the substitution, a bound refers only to the unconstrained type parameters
    def dependent(bound: ScType): Option[ScType] =
      Option(substitute(bound)).filter(_.hasRecursiveTypeParameters(typeParamIds)).map(undefine)

    val (constrained, unconstrained) = typeParams.partition(constraints.isApplicable(_))

    // The bounds of the unconstrained type parameters, which don't refer to other unconstrained ones
    val unconstrainedBounds = withSubstitutedBounds(ConstraintSystem.empty, unconstrained, substitute)

    def checkUpper(result: ConstraintsResult, tp: TypeParameter): ConstraintsResult =
      (result, solution.lowerMap.get(tp.typeParamId), dependent(tp.upperType)) match {
        case (cs: ConstraintSystem, Some(lower), Some(upper)) => lower.conforms(upper, cs)
        case _                                                => result
      }

    def checkLower(result: ConstraintsResult, tp: TypeParameter): ConstraintsResult =
      (result, solution.upperMap.get(tp.typeParamId), dependent(tp.lowerType)) match {
        case (cs: ConstraintSystem, Some(upper), Some(lower)) => lower.conforms(upper, cs)
        case _                                                => result
      }

    val checked = constrained.foldLeft(unconstrainedBounds: ConstraintsResult) { (result, tp) =>
      checkLower(checkUpper(result, tp), tp)
    }

    checked match {
      case ConstraintSystem(_) => true
      case _                   => false
    }
  }
}
