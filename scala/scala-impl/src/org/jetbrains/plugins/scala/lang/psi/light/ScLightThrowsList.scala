package org.jetbrains.plugins.scala.lang.psi.light

import com.intellij.psi.impl.light.LightReferenceListBuilder
import com.intellij.psi.{PsiClassType, PsiManager, PsiNamedElement, PsiReferenceList}
import org.jetbrains.plugins.scala.extensions.{ObjectExt, PsiNamedElementExt}
import org.jetbrains.plugins.scala.lang.psi.ScalaThrowsAnnotation
import org.jetbrains.plugins.scala.lang.psi.api.base.{ScAnnotation, ScAnnotationsHolder}
import org.jetbrains.plugins.scala.lang.psi.types.{Context, ScTypeExt}

private object ScLightThrowsList {
  def empty(manager: PsiManager): PsiReferenceList =
    new LightReferenceListBuilder(manager, PsiReferenceList.Role.THROWS_LIST)

  def apply(named: PsiNamedElement): PsiReferenceList = {
    named.nameContext match {
      case holder: ScAnnotationsHolder =>
        val refList = new LightReferenceListBuilder(holder.getManager, holder.getLanguage, PsiReferenceList.Role.THROWS_LIST)
        val throwsAnnotations = holder.annotations(ScalaThrowsAnnotation.QualifiedName)
        if (throwsAnnotations.nonEmpty && ScalaThrowsAnnotation.isAllowedOn(holder))
          throwsAnnotations.iterator
            .flatMap(annotation => fromClassArgument(annotation) ++ fromTypeArgument(annotation))
            .foreach(refList.addReference)

        refList
      case _ => empty(named.getManager)
    }
  }

  //for primary constructor `class throws[T <: Throwable](cause: String = "")` of `scala.throws`
  private def fromTypeArgument(annotation: ScAnnotation): Option[PsiClassType] = {
    val typeArgList = annotation.constructorInvocation.typeArgList

    for {
      taList    <- typeArgList
      typeArg   <- taList.typeArguments.headOption
      te        <- typeArg.typeElement
      tpe       <- te.`type`().toOption
      classType <- tpe.toPsiType.asOptionOf[PsiClassType]
    } yield classType
  }

  //for `def this(clazz: Class[T])` constructor or `scala.throws`
  private def fromClassArgument(annotation: ScAnnotation): Option[PsiClassType] = {
    implicit val context: Context = Context(annotation)

    for {
      expression <- annotation.constructorInvocation.args.flatMap(_.exprs.headOption)
      clazzType  <- expression.`type`().toOption
      exception  <- ScalaThrowsAnnotation.exceptionTypeFromClassArgument(clazzType)
    } yield exception
  }
}
