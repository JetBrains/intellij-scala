package org.jetbrains.plugins.scala.lang.psi

import com.intellij.psi.{CommonClassNames, PsiClassType}
import org.jetbrains.plugins.scala.{LatestScalaVersions, ScalaVersion}
import org.jetbrains.plugins.scala.extensions.{ObjectExt, PsiClassExt}
import org.jetbrains.plugins.scala.lang.psi.api.base.{ScAnnotationsHolder, ScMethodLike}
import org.jetbrains.plugins.scala.lang.psi.api.toplevel.typedef.ScGivenAliasDefinition
import org.jetbrains.plugins.scala.lang.psi.types.{Context, ScType, ScTypeExt}
import org.jetbrains.plugins.scala.lang.psi.types.api.{ExtractClass, ParameterizedType}
import org.jetbrains.plugins.scala.project.{ProjectPsiElementExt, ScalaLanguageLevel}

private[scala] object ScalaThrowsAnnotation {
  val QualifiedName: String = "scala.throws"

  private val Scala_3_3_10_RC1 = LatestScalaVersions.Scala_3_3.withMinor("10-RC1")
  private val Scala_3_9_1_RC1 = LatestScalaVersions.Scala_3_9.withMinor("1-RC1")
  private val Scala_3_10_1_RC1 = LatestScalaVersions.Scala_3_10.withMinor("1-RC1")

  def restrictsTargets(version: ScalaVersion): Boolean =
    version.languageLevel match {
      case ScalaLanguageLevel.Scala_3_3 => version >= Scala_3_3_10_RC1
      case ScalaLanguageLevel.Scala_3_9 => version >= Scala_3_9_1_RC1
      case _                           => version >= Scala_3_10_1_RC1
    }

  def isAllowedOn(owner: ScAnnotationsHolder): Boolean =
    isMethodOrConstructor(owner) || !owner.scalaMinorVersion.exists(restrictsTargets)

  def exceptionTypeFromClassArgument(argumentType: ScType)(implicit context: Context): Option[PsiClassType] = argumentType match {
    case ParameterizedType(ExtractClass(clazz), Seq(exceptionType)) if clazz.qualifiedName == CommonClassNames.JAVA_LANG_CLASS =>
      exceptionType.toPsiType.asOptionOf[PsiClassType]
    case _ => None
  }

  private def isMethodOrConstructor(owner: ScAnnotationsHolder): Boolean = owner match {
    // The compiler parses a concrete, non-inline given alias without parameters as a val.
    case alias: ScGivenAliasDefinition =>
      alias.getModifierList.isInline || alias.hasTypeParameters || !alias.isParameterless
    case _: ScMethodLike => true
    case _               => false
  }
}
