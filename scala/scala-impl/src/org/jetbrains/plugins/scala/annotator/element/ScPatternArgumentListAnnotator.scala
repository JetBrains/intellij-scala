package org.jetbrains.plugins.scala.annotator.element

import com.intellij.codeInspection.ProblemHighlightType
import com.intellij.openapi.project.DumbAware
import org.jetbrains.plugins.scala.ScalaBundle
import org.jetbrains.plugins.scala.annotator.ScalaAnnotationHolder
import org.jetbrains.plugins.scala.lang.psi.api.base.patterns.{ScPattern, ScPatternArgumentList}

object ScPatternArgumentListAnnotator extends ElementAnnotator[ScPatternArgumentList] with DumbAware {

  override def annotate(element: ScPatternArgumentList, typeAware: Boolean)
                       (implicit holder: ScalaAnnotationHolder): Unit = {
    element.patterns.view.dropRight(1).flatMap(ScPattern.sequenceWildcard).foreach { wildcard =>
      holder.createWarningAnnotation(
        wildcard,
        ScalaBundle.message("vararg.pattern.must.be.last.pattern"),
        ProblemHighlightType.GENERIC_ERROR
      )
    }
  }
}
