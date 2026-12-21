package org.jetbrains.plugins.scala.annotator.element

import com.intellij.openapi.project.DumbAware
import org.jetbrains.plugins.scala.ScalaBundle
import org.jetbrains.plugins.scala.annotator.template.PrivateBeanProperty
import org.jetbrains.plugins.scala.annotator.{ScalaAnnotationHolder, isDumbMode}
import org.jetbrains.plugins.scala.extensions.{PsiClassExt, PsiElementExt}
import org.jetbrains.plugins.scala.lang.psi.ScalaThrowsAnnotation
import org.jetbrains.plugins.scala.lang.psi.api.base.{ScAnnotation, ScAnnotationsHolder}
import org.jetbrains.plugins.scala.lang.psi.types.{Context, ScTypeExt}

object ScAnnotationAnnotator extends ElementAnnotator[ScAnnotation] with DumbAware {

  override def annotate(element: ScAnnotation, typeAware: Boolean)
                       (implicit holder: ScalaAnnotationHolder): Unit = {
    implicit val context: Context = Context(element)

    PrivateBeanProperty.annotate(element, typeAware)

    if (typeAware && !isDumbMode(using element.getProject)) {
      for {
        tpe <- element.typeElement.`type`().toOption
        cls <- tpe.extractClass
      } {
        if (!cls.annotationType)
          holder.createErrorAnnotation(element.annotationExpr, ScalaBundle.message("annotator.error.annotation.type.expected"))
        else if (cls.qualifiedName == ScalaThrowsAnnotation.QualifiedName && hasInvalidThrowsTarget(element))
          holder.createErrorAnnotation(element, ScalaBundle.message("annotator.error.throws.invalid.target"))
      }
    }
  }

  private def hasInvalidThrowsTarget(annotation: ScAnnotation): Boolean =
    annotation.parentOfType[ScAnnotationsHolder].exists { owner =>
      owner.annotations.contains(annotation) && !ScalaThrowsAnnotation.isAllowedOn(owner)
    }
}
