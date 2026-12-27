package org.jetbrains.plugins.scala.externalLibraries.bm4

import com.intellij.openapi.project.Project
import com.intellij.psi.PsiElement
import org.jetbrains.plugins.scala.lang.psi.impl.ScalaPsiFactory

/**
  * See: https://github.com/oleg-py/better-monadic-for
 */
class BetterMonadicForSupport(project: Project) {
  private val implicit0: PsiElement = {
    val text =
    """
      |object implicit0 {
      | def unapply[A](a: A): Option[A] = ???
      |}
    """.stripMargin

    val file = ScalaPsiFactory.detached(using project).createFile(text.trim)
    file.typeDefinitions.head
  }

  val syntheticDeclarations: Seq[PsiElement] = Seq(
    implicit0
  )
}

object BetterMonadicForSupport {
  def apply(project: Project): BetterMonadicForSupport =
    project.getService(classOf[BetterMonadicForSupport])
}
