package org.jetbrains.plugins.scala.lang.psi.types

import com.intellij.lang.jvm.JvmModifier
import com.intellij.openapi.components.Service
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiClass
import org.jetbrains.plugins.scala.extensions.PsiClassExt
import org.jetbrains.plugins.scala.lang.psi.api.statements.ScTypeAliasDeclaration
import org.jetbrains.plugins.scala.lang.psi.impl.toplevel.typedef.MixinNodes
import org.jetbrains.plugins.scala.lang.psi.types.ScMatchType.MatchTypeCase
import org.jetbrains.plugins.scala.lang.psi.types.api._
import org.jetbrains.plugins.scala.lang.psi.types.api.designator.DesignatorOwner
import org.jetbrains.plugins.scala.lang.psi.types.nonvalue.ScTypePolymorphicType
import org.jetbrains.plugins.scala.lang.psi.types.recursiveUpdate.ScSubstitutor
import org.jetbrains.plugins.scala.lang.psi.types.result.{Failure, TypeResult}
import org.jetbrains.plugins.scala.lang.psi.{ScalaPsiBundle, ScalaPsiUtil}
import org.jetbrains.plugins.scala.project.ProjectContext
import org.jetbrains.plugins.scala.util.ScEquivalenceUtil

import java.util.concurrent.{ConcurrentHashMap, ConcurrentMap}
import scala.annotation.tailrec
import scala.collection.immutable.{ArraySeq, SeqMap}
import scala.util.control.NoStackTrace


case class ScMatchType(
  scrutinee:  ScType,
  cases:      Seq[MatchTypeCase],
  upperBound: Option[ScType]
) extends ScalaType with ValueType {
  override def visitType(visitor: ScalaTypeVisitor): Unit = visitor.visitMatchType(this)

  override implicit def projectContext: ProjectContext = scrutinee.projectContext

  def reduce: TypeResult = ScMatchType.reduce(this)

  private def checkCases(
    cases:       Seq[MatchTypeCase],
    otherCases:  Seq[MatchTypeCase],
    constraints: ConstraintSystem,
    falseUndef:  Boolean
  ): ConstraintsResult =
    if (cases.size != otherCases.size) ConstraintsResult.Left
    else {
      var combinedConstraints: ConstraintsResult = constraints

      val lIter = cases.iterator
      val rIter = otherCases.iterator

      while (combinedConstraints.isRight && lIter.hasNext) {
        val (lPat, lBody) = lIter.next().apply()
        val (rPat, rBody) = rIter.next().apply()

        val patEquiv = lPat.equiv(rPat, combinedConstraints.constraints)

        patEquiv match {
          case ConstraintsResult.Left =>
            combinedConstraints = ConstraintsResult.Left
          case patCs: ConstraintSystem =>
            combinedConstraints = combinedConstraints.constraints + patCs
        }

        combinedConstraints = lBody.equiv(rBody, combinedConstraints.constraints, falseUndef)
      }

      combinedConstraints
    }

  override def equivInner(
    other:       ScType,
    constraints: ConstraintSystem,
    falseUndef:   Boolean
  )(implicit
    context: Context
  ): ConstraintsResult = other match {
    case mt: ScMatchType =>
      val scrutineeEquiv = scrutinee.equiv(mt.scrutinee, constraints, falseUndef = false)

      scrutineeEquiv match {
        case ConstraintsResult.Left => ConstraintsResult.Left
        case cs: ConstraintSystem   => checkCases(cases, mt.cases, cs, falseUndef)
      }
    case other =>
      //Match type and its redex are mutual subtypes
      reduce.fold(
        _ => ConstraintsResult.Left,
        _.equivInner(other, constraints, falseUndef)
      )
  }
}

object ScMatchType {
  object Reduced {
    def unapply(tpe: ScMatchType): Option[ScType] = tpe.reduce.toOption
  }

  type MatchTypeCase = () => (ScType, ScType)

  private val maxRecursionDepth = 50

  private def reductionCache(project: Project): ConcurrentMap[ScType, ContextDependent[TypeResult]] =
    project.getService(classOf[MatchTypeReductionCacheService]).reductionCache

  def clearReductionCache(project: Project): Unit = reductionCache(project).clear()

  private final val NoReduction = -1

  /** Set while a reduction failure is described: alias applications are not reduced meanwhile, see [[failureText]]. */
  private final val DescribingFailure = scala.Int.MaxValue

  /**
   * The depth of the reduction in progress on this thread, [[NoReduction]] if there is none. A reduction started by
   * [[reduce]] is at depth 0, a nested one ([[reduceNested]]) is one level deeper than the reduction in progress.
   */
  private val currentReductionDepth: ThreadLocal[Int] = ThreadLocal.withInitial(() => NoReduction)

  /**
   * The body of an applied type alias definition, reduced if it is a match type that can be reduced, as dotc's
   * `tryNormalize` does when it looks through an applied type: dealiasing `Tuple.Map[Tuple1[A], F]` gives
   * `F[A] *: Tuple.Map[EmptyTuple, F]`, not the match type. A match type that is stuck, or that reduces to the alias
   * application itself, is kept.
   *
   * Only a match type on a ground scrutinee is reduced here; on an abstract one, reduction is left to the callers
   * that reduce explicitly, since [[reduce]] is not always right about it: dotc keeps `NamedTuple.Names[X]` stuck
   * for an abstract `X`, while [[reduce]] matches `X` against `NamedTuple[n, _]` and yields the pattern variable `n`.
   *
   * An alias expanded during a reduction, e.g. in its result, is reduced one level deeper than it, as a match type in
   * its result is ([[reduceNested]]), instead of starting a new reduction. A recursive alias such as
   * `type Rec[A] = A match { case String => Opt[Rec[String]] }` then exceeds the depth limit, which fails the reduction
   * in progress. The match types are fresh instances at each level (their cases are closures), so a guard keyed by
   * them would not stop the recursion.
   *
   * @param application the alias application whose body this is
   */
  def reducedAliasBody(body: TypeResult, application: ScType)(implicit context: Context): TypeResult = body match {
    case Right(mt: ScMatchType) if currentReductionDepth.get != DescribingFailure && isGround(mt.scrutinee) =>
      val redex =
        if (currentReductionDepth.get == NoReduction) mt.reduce
        else                                          reduceNested(mt)

      redex match {
        case Right(redex) if redex != application => Right(redex)
        case _                                    => body
      }
    case _ => body
  }

  private def withReductionDepth[T](depth: Int)(body: => T): T = {
    val enclosingDepth = currentReductionDepth.get
    currentReductionDepth.set(depth)
    try body
    finally currentReductionDepth.set(enclosingDepth)
  }

  /**
   * Reduces a match type met during the reduction in progress, e.g. in its result, one level deeper than it.
   * Exceeding the depth limit fails the reduction started by [[reduce]].
   */
  private def reduceNested(mt: ScMatchType)(implicit context: Context): TypeResult = {
    val depth = currentReductionDepth.get + 1
    if (depth >= maxRecursionDepth) throw new MaximumRecursionDepthExceeded
    withReductionDepth(depth)(reduceCases(mt))
  }

  /**
   * The text of a type in a reduction failure message. The presentation looks through aliases (`FunctionType`), which
   * reduces the applications of match type aliases in the type; the failure of a reduction, e.g. of a recursive alias,
   * must not start another one, so they are not reduced meanwhile.
   */
  private def failureText(tpe: ScType): String = withReductionDepth(DescribingFailure)(tpe.canonicalText)

  /**
   * No type parameters, inference variables, existential arguments or abstract type members. An opaque type, which
   * is a declaration outside its scope (e.g. `NamedTuple` from the library), is a fixed type, not an unknown one.
   */
  private def isGround(tpe: ScType): Boolean = !tpe.subtypeExists {
    case _: TypeParameterType | _: UndefinedType | _: ScAbstractType | _: ScExistentialArgument => true
    case DesignatorOwner(decl: ScTypeAliasDeclaration)                                         => !decl.hasModifierProperty("opaque")
    case _                                                                                     => false
  }

  @Service(Array(Service.Level.PROJECT))
  private final class MatchTypeReductionCacheService {
    val reductionCache: ConcurrentMap[ScType, ContextDependent[TypeResult]] = new ConcurrentHashMap()
  }

  /**
   * Reduces a match type at depth 0, also when another reduction is in progress (e.g. when conformance reduces a match
   * type during it): the result is cached, so it must not depend on how deep the caller is.
   */
  def reduce(tpe: ScMatchType): TypeResult = {
    val cache           = reductionCache(tpe.projectContext)
    val resultInContext = Option(cache.get(tpe)).getOrElse(new ContextDependent())

    //@TODO: smart caching of intermediate results?
    val result = resultInContext.get.getOrElse {
      try {
        val (value, valueInContext) =
          resultInContext.updatedUsing(ctx => withReductionDepth(0)(reduceCases(tpe)(using ctx)))

        cache.put(tpe, valueInContext)
        value
      } catch {
        case _: MaximumRecursionDepthExceeded =>
          Failure(
            ScalaPsiBundle.message("match.type.recursion.depth.exceeded", failureText(tpe))
          )(using tpe.projectContext)
      }
    }

    result
  }

  /** Reduces a match type at the depth set by [[reduce]] or [[reduceNested]]. */
  private def reduceCases(
    tpe: ScMatchType
  )(implicit
    ctx: Context
  ): TypeResult = {
      implicit val pc: ProjectContext = tpe.projectContext

      val scrutinee = tpe.scrutinee

      def matchCase(pat: ScType): MatchResult = {
        val typeVarsBuilder = ArraySeq.newBuilder[TypeParameter]

        def isTypeVar(tpt: TypeParameterType): Boolean = {
          val firstChar = tpt.name.charAt(0)
          firstChar.isLower || firstChar == '_'
        }

        pat.visitRecursively {
          case tpt: TypeParameterType if isTypeVar(tpt) => typeVarsBuilder += tpt.typeParameter
          case _                                        => ()
        }

        val typeVars    = typeVarsBuilder.result()
        val undefSubst  = ScSubstitutor.undefineTypeParams(typeVars)
        val conformance = scrutinee.conforms(undefSubst(pat), ConstraintSystem.empty)

        lazy val reductionFailure: MatchResult =
          if (isProvablyDisjoint(pat, scrutinee)) MatchResult.Disjoint
          else                                    MatchResult.Stuck

        conformance match {
          case cs: ConstraintSystem =>
            val substBounds = cs.substitutionBounds(canThrowSCE = false)

            substBounds match {
              case Some(bounds) => MatchResult.Reduced(bounds.substitutor)
              case None         => reductionFailure
            }
          case _ => reductionFailure

        }
      }

      @tailrec
      def aux(
        remainingCases: Iterator[MatchTypeCase],
      ): TypeResult =
        if (remainingCases.isEmpty)
          Failure(
            ScalaPsiBundle.message(
              "match.type.no.cases.match.scrutinee",
              failureText(scrutinee)
            )
          )
        else {
          val (casePat, caseRes) = remainingCases.next().apply()
          val matchResult        = matchCase(casePat)

          matchResult match {
            case MatchResult.Reduced(subst) =>
              val substedRes = subst(caseRes)
              //TODO: indirect aliases to match types
              val dealiased = substedRes.removeAliasDefinitions()

              val reducedRec = dealiased.updateRecursively {
                case mt: ScMatchType => reduceNested(mt).getOrElse(mt)
              }

              Right(reducedRec)
            case MatchResult.Stuck =>
              Failure(
                ScalaPsiBundle.message(
                  "match.type.non.disjoint.case",
                  failureText(scrutinee),
                  failureText(casePat)
                )
              )
            case MatchResult.Disjoint =>
              aux(remainingCases)
          }
        }

      aux(tpe.cases.iterator)
    }

  private class MaximumRecursionDepthExceeded extends NoStackTrace

  sealed trait MatchResult
  object MatchResult {
    case class Reduced(subst: ScSubstitutor) extends MatchResult
    case object Disjoint                     extends MatchResult
    case object Stuck                        extends MatchResult
  }

  private def isProvablyDisjoint(lhs: PsiClass, rhs: PsiClass): Boolean = {
    def eitherDerivesFromAnother(l: PsiClass, r: PsiClass): Boolean =
      ScEquivalenceUtil.areClassesEquivalent(l, r) ||
        ScalaPsiUtil.isInheritorDeep(l, r) ||
        ScalaPsiUtil.isInheritorDeep(r, l)

    // dotc's `smallestNonTraitBase`: the class itself, or the first class in its linearization that is not a trait
    // (a Scala trait or a Java interface). dotc always finds one, as each linearization ends in `Any`; here `Object`
    // is missing without a JDK. Such a base, which every class derives from, never makes two classes disjoint, so
    // without one the rule doesn't apply.
    def smallestBaseNonTrait(cls: PsiClass): Option[PsiClass] =
      (Iterator.single(cls) ++ MixinNodes.allSuperClassesWithSubst(cls).keysIterator).find(!_.isInterface)

    def haveUnrelatedNonTraitBases: Boolean =
      smallestBaseNonTrait(lhs).zip(smallestBaseNonTrait(rhs)).exists { case (l, r) => !eitherDerivesFromAnother(l, r) }

    if (eitherDerivesFromAnother(lhs, rhs))
      false
    else if (lhs.hasModifier(JvmModifier.FINAL) || rhs.hasModifier(JvmModifier.FINAL))
      true
    else if (haveUnrelatedNonTraitBases)
      true
    else if (lhs.isSealed) lhs.directInheritorsOfSealed.forall(isProvablyDisjoint(_, rhs))
    else if (rhs.isSealed) rhs.directInheritorsOfSealed.forall(isProvablyDisjoint(_, lhs))
    else                   false
  }

  private def isProvablyDisjointTypeArgs(
    lhsArgs: Seq[ScType],
    rhsArgs: Seq[ScType],
    tparams: Seq[TypeParameter]
  ): Boolean = {
    lhsArgs.lazyZip(rhsArgs).lazyZip(tparams).exists { case (l, r, tparam) =>
      if (tparam.isCovariant)          isProvablyDisjoint(l, r) /* && hasFieldOfType(cls, tparam) @TODO */
      else if (tparam.isContravariant) false
      else                             isProvablyDisjoint(l, r)
    }
  }

  /**
   * The notion of disjointness is intuitively based on the following properties of scala language:
   * 1. Single inheritance of classes
   * 2. Inability to inherit from final classes
   * 3. Sealed traits having a known set of direct inheritors
   * 4. Constant types/singleton paths with distinct values are disjoint
   */
  private def isProvablyDisjoint(lhs: ScType, rhs: ScType): Boolean = {
    @tailrec
    def disjointnessBoundary(tpe: ScType): ScType = tpe match {
      case downer: DesignatorOwner =>
        downer.extractDesignatorSingleton match {
          case Some(extracted) => disjointnessBoundary(extracted)
          case None            => downer
        }
      case TypeConstructor(etaExpansion)    => etaExpansion
      case tpt: TypeParameterType           => disjointnessBoundary(tpt.upperType)
      case AliasType(_, _, Right(upper), _) => disjointnessBoundary(upper)
      case mt: ScMatchType                  => mt.reduce.toOption.orElse(mt.upperBound).getOrElse(mt)
      case tp                               => tp
    }

    def isBaseClassWithDisjointArgs(
      cls:      PsiClass,
      lhsSubst: ScSubstitutor,
      rhsSubst: ScSubstitutor
    ): Boolean = {
      val typeParams = cls.getTypeParameters.instantiate
      val superType  = ScParameterizedType(ScalaType.designator(cls), typeParams.map(TypeParameterType(_)))

      (lhsSubst(superType), rhsSubst(superType)) match {
        case (ParameterizedType(_, lhsArgs), ParameterizedType(_, rhsArgs)) =>
          isProvablyDisjointTypeArgs(lhsArgs, rhsArgs, typeParams)
        case _ => false
      }
    }

    def haveCommonBaseWithDisjointArgs(
      lhs:              PsiClass,
      lhsTypeArgsSubst: ScSubstitutor,
      rhs:              PsiClass,
      rhsTypeArgsSubst: ScSubstitutor
    ): Boolean = {
      val rhsBaseClasses = SeqMap(rhs -> rhsTypeArgsSubst) ++ MixinNodes.allSuperClassesWithSubst(rhs)
      val lhsBaseClasses = SeqMap(lhs -> lhsTypeArgsSubst) ++ MixinNodes.allSuperClassesWithSubst(lhs)

      val commonBaseClasses =
        lhsBaseClasses.filter {
          case (cls, _) => rhsBaseClasses.contains(cls)
        }

      def isAncestorToAnotherCommonBaseClass(ancestorCls: PsiClass): Boolean =
        commonBaseClasses.exists {
          case (childCls, _) =>
            childCls != ancestorCls &&
              ScalaPsiUtil.isInheritorDeep(childCls, ancestorCls)
        }

      commonBaseClasses.exists { case (baseClass, lhsSubst) =>
        !isAncestorToAnotherCommonBaseClass(baseClass) &&
          isBaseClassWithDisjointArgs(
            baseClass,
            lhsSubst.followed(lhsTypeArgsSubst),
            rhsBaseClasses(baseClass).followed(rhsTypeArgsSubst)
          )
      }
    }

    (disjointnessBoundary(lhs), disjointnessBoundary(rhs)) match {
      case (lhs, rhs) if lhs.isAny || rhs.isAny => false
      case (lhs, rhs) if lhs.isNothing || rhs.isNothing || lhs.isAnyKind || rhs.isAnyKind => true
      case (lhs: ValType, rhs) if lhs != rhs => true
      case (lhs, rhs: ValType) if lhs != rhs => true
      case (lhs, ScOrType(orLhs, orRhs)) =>
        isProvablyDisjoint(lhs, orLhs) && isProvablyDisjoint(lhs, orRhs)
      case (lhs, ScAndType(andLhs, andRhs)) =>
        isProvablyDisjoint(lhs, andLhs) || isProvablyDisjoint(lhs, andRhs)
      case (ScTypePolymorphicType(lhsRes, lhsParams), ScTypePolymorphicType(rhsRes, rhsParams)) =>
        lhsParams.size == rhsParams.size && isProvablyDisjoint(lhsRes, rhsRes)
      case (_: ScTypePolymorphicType, _)                      => true
      case (_, _: ScTypePolymorphicType)                      => true
      case (ScLiteralType(lhsValue), ScLiteralType(rhsValue)) => lhsValue != rhsValue
      case (lhs: DesignatorOwner, rhs: DesignatorOwner) if lhs.isSingleton && rhs.isSingleton =>
        lhs.element != rhs.element
      case (DesignatorOwner(lhsCls: PsiClass), DesignatorOwner(rhsCls: PsiClass)) =>
        isProvablyDisjoint(lhsCls, rhsCls)
      case (lhs @ ExtractClass(lhsCls), rhs @ ExtractClass(rhsCls)) =>
        val lhsSubst = lhs.removeAliasDefinitions() match {
          case ParameterizedType(_, targs) => ScSubstitutor.bind(lhsCls.getTypeParameters.instantiate, targs)
          case _                           => ScSubstitutor.empty
        }

        val rhsSubst = rhs.removeAliasDefinitions() match {
          case ParameterizedType(_, targs) => ScSubstitutor.bind(rhsCls.getTypeParameters.instantiate, targs)
          case _                           => ScSubstitutor.empty
        }

        isProvablyDisjoint(lhsCls, rhsCls) ||
          haveCommonBaseWithDisjointArgs(lhsCls, lhsSubst, rhsCls, rhsSubst)
      case _ => false
    }
  }
}
