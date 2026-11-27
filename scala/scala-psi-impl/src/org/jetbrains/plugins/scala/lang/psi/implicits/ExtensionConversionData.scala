package org.jetbrains.plugins.scala.lang.psi.implicits

import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiElement
import org.jetbrains.plugins.scala.extensions._
import org.jetbrains.plugins.scala.lang.psi.ElementScope
import org.jetbrains.plugins.scala.lang.psi.api.InferUtil
import org.jetbrains.plugins.scala.lang.psi.api.statements.ScFunction
import org.jetbrains.plugins.scala.lang.psi.api.statements.params.TypeParamIdOwner
import org.jetbrains.plugins.scala.lang.psi.types.api.{FunctionType, TypeParameter}
import org.jetbrains.plugins.scala.lang.psi.types.{ConstraintSystem, Context, ScType, ScTypeExt}
import org.jetbrains.plugins.scala.lang.resolve.processor.{BaseProcessor, MethodResolveProcessor, ResolveProcessor}
import org.jetbrains.plugins.scala.lang.resolve.{ResolveTargets, ScalaResolveResult, ScalaResolveState}
import org.jetbrains.plugins.scala.project.ProjectContext

case class ExtensionConversionData(
  place:                   PsiElement,
  ref:                     PsiElement,
  refName:                 String,
  processor:               BaseProcessor,
  noApplicability:         Boolean,
  withoutImplicitsForArgs: Boolean
) {
  val kinds: Set[ResolveTargets.Value] = processor.kinds
}

object ExtensionConversionHelper {

  def specialExtractParameterType(resolveResult: ScalaResolveResult)(implicit context: Context): Option[ScType] =
    InferUtil.extractImplicitParameterType(resolveResult).flatMap {
      case FunctionType(resultType, _) => Some(resultType)
      case implicitParameterType =>
        implicit val project: Project = resolveResult.element.getProject
        for {
          functionType <- ElementScope(project).cachedFunction1Type
          substituted  <- implicitParameterType.conforms(functionType, ConstraintSystem.empty) match {
            case ConstraintSystem(substitutor) => Some(substitutor(functionType))
            case _                             => None
          }

          (resultType, _) <- FunctionType.unapply(substituted.removeAbstracts)
        } yield resultType
    }

  /**
   * The ids of the type parameters of `conversion`, which the parameter types of its implicit clauses refer to,
   * including those of its context bounds
   */
  def typeParamIdsInImplicitClauses(conversion: ScalaResolveResult): Set[Long] = conversion.element match {
    case function: ScFunction if function.hasTypeParameters =>
      val implicitParamTypes = function.effectiveParameterClauses.filter(_.isImplicit).flatMap(_.paramTypes)

      function.typeParameters
        .map(TypeParameter(_))
        .filter(tp => implicitParamTypes.exists(paramType => !tp.varianceInType(paramType).isBivariant))
        .map(_.typeParamId)
        .toSet
    case _ => Set.empty
  }

  /**
   * The type parameters of a conversion, which are left uninstantiated in Scala 3, until the selected member
   * is invoked: those, which occur non-variantly in its result type, including the bounds of the other type
   * parameters (see `variancesWithBounds` in `InferUtil`), unless the implicit clauses of the conversion refer to them,
   * see `keepsConversionTypeParametersOpen` in `ImplicitCollector`
   *
   * @param idsInImplicitClauses see [[typeParamIdsInImplicitClauses]]
   */
  def conversionTypeParametersKeptOpen(
    resultType:           ScType,
    typeParams:           Seq[TypeParameter],
    idsInImplicitClauses: Set[Long]
  ): Seq[TypeParameter] = {
    val variances = InferUtil.variancesWithBounds(resultType, typeParams)

    typeParams.filter { tp =>
      !tp.lowerType.equiv(tp.upperType) &&
        !idsInImplicitClauses.contains(tp.typeParamId) &&
        variances.get(tp.typeParamId).exists(_.isInvariant)
    }
  }

  def extensionConversionCheck(
    data:      ExtensionConversionData,
    candidate: ScalaResolveResult
  )(implicit context: Context): Option[ScalaResolveResult] = {
    ProgressManager.checkCanceled()
    import data._

    specialExtractParameterType(candidate).filter(
      checkHasMethodFast(data, _)
    ).flatMap { tp =>
      if (!noApplicability && processor.isInstanceOf[MethodResolveProcessor]) {
        val typeParams = candidate match {
          case ScalaResolveResult(function: ScFunction, _) if function.hasTypeParameters =>
            // the type parameters, which the converted type narrows, are among the unresolved ones with the narrowed bounds,
            // see `keepsConversionTypeParametersOpen` in `ImplicitCollector`
            val unresolved =
              candidate.unresolvedTypeParameters.getOrElse(Seq.empty).map(tp => tp.typeParamId -> tp).toMap

            function.typeParameters.map(tp => unresolved.getOrElse(tp.typeParamId, TypeParameter(tp)))
          case _ => Seq.empty
        }

        // In Scala 3 the type parameters, which are kept open (see conversionTypeParametersKeptOpen), are inferred
        // by the invocation of the member, with the bounds narrowed by the converted type, rather than instantiated by
        // this check, see `keepsConversionTypeParametersOpen` in `ImplicitCollector`
        val keptOpenIds =
          if (!place.isInScala3File) Set.empty[Long]
          else
            conversionTypeParametersKeptOpen(tp, typeParams, typeParamIdsInImplicitClauses(candidate))
              .map(_.typeParamId)
              .toSet

        findInType(tp, data, typeParams).map { foundInType =>
          typeParams match {
            case Seq() => candidate
            case _     => update(candidate, foundInType, keptOpenIds)
          }
        }
      }
      else Some(candidate)
    }
  }

  private def update(candidate: ScalaResolveResult, foundInType: ScalaResolveResult, keptOpenIds: Set[Long])
                    (implicit context: ProjectContext = foundInType.projectContext): ScalaResolveResult = {

    // The member application instantiates these type parameters before they drive context argument search.
    // Use compiler-compatible widening here, while preserving types whose bounds require a singleton.
    foundInType.applicabilityConstraints.removeTypeParamIds(keptOpenIds).toInstantiationSubst match {
      case Some(substitutor) =>
        val parameterType = candidate.inferredType

        val combinedSubstitutor = candidate.substitutor.followed(foundInType.substitutor).followed(substitutor)
        candidate.copy(
          subst = combinedSubstitutor,
          inferredType = parameterType.map(combinedSubstitutor)
        )
      case _ => candidate
    }
  }

  private def findInType(
    tp:         ScType,
    data:       ExtensionConversionData,
    typeParams: Seq[TypeParameter]
  ): Option[ScalaResolveResult] =
    extractMethodResolveProc(data, typeParams).flatMap { processor =>
      processor.processType(tp, data.place, ScalaResolveState.empty)
      processor.candidatesS.find(_.isApplicable())
    }

  private def extractMethodResolveProc(
    data:       ExtensionConversionData,
    typeParams: Seq[TypeParameter]
  ): Option[MethodResolveProcessor] = {
    import data._

    processor
      .asOptionOf[MethodResolveProcessor]
      .map { processor =>
        processor.copy(
          ref                = ref,
          refName            = refName,
          prevTypeInfo       = typeParams,
          kinds              = kinds,
          noImplicitsForArgs = withoutImplicitsForArgs
        )
      }
  }

  private def checkHasMethodFast(data: ExtensionConversionData, tp: ScType) = {
    import data._

    val newProc = new ResolveProcessor(kinds, ref, refName)
    newProc.processType(tp, place, ScalaResolveState.empty)
    newProc.candidatesS.nonEmpty
  }
}
