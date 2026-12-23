package org.jetbrains.plugins.scala.lang.scaladoc.psi.impl

import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.util.TextRange
import com.intellij.psi.util.{CachedValueProvider, CachedValuesManager, PsiModificationTracker}
import com.intellij.psi.{PsiElement, PsiReference, PsiReferenceBase}
import org.jetbrains.plugins.scala.lang.scaladoc.parser.parsing.ScaladocMarkdownParsing
import org.jetbrains.plugins.scala.lang.scaladoc.parser.parsing.markdown.ScalaDocFootnotes
import org.jetbrains.plugins.scala.lang.scaladoc.psi.api.ScDocComment

/**
 * The label of a footnote reference `[^label]`, which refers to the definition `[^label]: text`
 * in the same part of the comment (SCL-26683).
 *
 * The comment holds the references, because a footnote is no element of its own, see [[ScalaDocFootnotes]].
 *
 * @param definitionInComment the offset of the definition in the text of the comment
 */
final class ScDocFootnoteReference private(comment: ScDocComment, labelInComment: TextRange, definitionInComment: Int)
  extends PsiReferenceBase[ScDocComment](comment, labelInComment, /*soft = */ true) {

  override def resolve(): PsiElement = comment.findElementAt(definitionInComment)
}

object ScDocFootnoteReference {
  private val NoReferences = PsiReference.EMPTY_ARRAY

  /** The references to the footnotes that are defined in the comment, if the Scaladoc of the comment renders footnotes. */
  def referencesIn(comment: ScDocComment): Array[PsiReference] =
    CachedValuesManager.getCachedValue(comment, () => CachedValueProvider.Result.create(
      findReferencesIn(comment),
      PsiModificationTracker.MODIFICATION_COUNT,
      // The version of Scaladoc is the one of the module
      ProjectRootManager.getInstance(comment.getProject),
    ))

  private def findReferencesIn(comment: ScDocComment): Array[PsiReference] =
    ScalaDocFootnotes.markdownTreeOf(comment) match {
      case Some((markdown, markdownTree)) =>
        val offsetInComment = ScaladocMarkdownParsing.offsetInComment(comment.getText)

        val references = for {
          part       <- ScalaDocFootnotes.partsOf(markdown, markdownTree)
          reference  <- part.references
          definition <- part.definitionMarkers.get(part.labelOf(reference))
        } yield {
          // The label is between "[^" and "]"
          val label = new TextRange(offsetInComment(reference.getStartOffset + 2), offsetInComment(reference.getEndOffset - 1))
          new ScDocFootnoteReference(comment, label, offsetInComment(definition.getStartOffset)): PsiReference
        }
        if (references.isEmpty) NoReferences else references.toArray
      case None => NoReferences
    }
}
