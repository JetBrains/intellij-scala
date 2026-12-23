package org.jetbrains.plugins.scala.editor.documentationProvider

import org.intellij.markdown.ast.{ASTNode, CompositeASTNode}
import org.intellij.markdown.html.{GeneratingProvider, HtmlGenerator, HtmlGeneratorKt, TransparentInlineHolderProvider, TrimmingInlineHolderProvider}
import org.intellij.markdown.parser.LinkMap
import org.intellij.markdown.{IElementType, MarkdownElementTypes}
import org.jetbrains.plugins.scala.editor.documentationProvider.ScalaDocContentGeneratorMarkdown.Footnotes
import org.jetbrains.plugins.scala.lang.scaladoc.parser.parsing.ScaladocMarkdownParsing
import org.jetbrains.plugins.scala.lang.scaladoc.parser.parsing.markdown.{ScalaDocFootnotes, ScalaDocMarkdownFlavour, ScalaDocTagMarkerBlock}
import org.jetbrains.plugins.scala.lang.scaladoc.psi.api.{ScDocComment, ScDocTag}

import java.net.URI
import scala.jdk.CollectionConverters._

class ScalaDocContentGeneratorMarkdown(comment: ScDocComment) extends ScalaDocContentGenerator {
  private val (markdown, markdownTree) = ScalaDocContentGeneratorMarkdown.markdownData(comment)
  private val lookupTag: Map[ScDocTag, (ASTNode, Int)] = {
    comment.tags
      .zip(ScalaDocContentGeneratorMarkdown.tagBlocksIn(markdownTree).zipWithIndex)
      .toMap
  }

  /** The footnotes of the part that is being rendered. */
  private var footnotes = Footnotes.Empty

  /**
   * @param unwrapsFirstParagraph Inside a tag, we don't want the first paragraph to be wrapped into a p-tag
   *                              (which is the default behaviour and correct for other paragraphs).
   *                              Otherwise, the text will be moved to the next line.
   */
  private def createFlavour(unwrapsFirstParagraph: Boolean): ScalaDocMarkdownFlavour = new ScalaDocMarkdownFlavour.WithScalaSyntaxHighlighting(comment.getProject) {
    override def createHtmlGeneratingProviders(linkMap: LinkMap, uri: URI): java.util.Map[IElementType, GeneratingProvider] = {
      val parent = super.createHtmlGeneratingProviders(linkMap, uri)
      if (unwrapsFirstParagraph) {
        parent.put(
          MarkdownElementTypes.PARAGRAPH,
          new TrimmingInlineHolderProvider {
            private var firstParagraph = true

            override def processNode(visitor: HtmlGenerator#HtmlGeneratingVisitor, text: String, node: ASTNode): Unit = {
              val isFirst = firstParagraph
              firstParagraph = false
              if (isFirst) {
                super.processNode(visitor, text, node)
              } else {
                visitor.consumeTagOpen(node, "p", Array.empty, false)
                super.processNode(visitor, text, node)
                visitor.consumeTagClose("p")
              }
            }
          }
        )
      }
      parent.put(
        ScalaDocFootnotes.REFERENCE,
        (visitor: HtmlGenerator#HtmlGeneratingVisitor, text: String, node: ASTNode) =>
          footnotes.referenceHtml(node) match {
            case Some(html) => visitor.consumeHtml(html)
            // Scaladoc shows a reference that has no definition as it is written
            case None => new TransparentInlineHolderProvider().processNode(visitor, text, node)
          }
      )
      // The definitions are shown after the part that they are in
      parent.put(ScalaDocFootnotes.DEFINITION, (_: HtmlGenerator#HtmlGeneratingVisitor, _: String, _: ASTNode) => ())
      parent
    }
  }

  private val markdownFlavour = createFlavour(unwrapsFirstParagraph = false)
  private val markdownFlavourForTags = createFlavour(unwrapsFirstParagraph = true)

  private def generateHtml(markdown: String, node: ASTNode, flavour: ScalaDocMarkdownFlavour): String =
    new HtmlGenerator(
      markdown,
      node,
      flavour,
      false
    ).generateHtml(new HtmlGenerator.DefaultTagRenderer(HtmlGeneratorKt.getDUMMY_ATTRIBUTES_CUSTOMIZER, false))

  /**
   * Scaladoc lists the footnotes that are referred to below the part that defines them.
   * The definitions of the description are not known in a tag, nor the ones of a tag elsewhere.
   */
  private def withFootnotesOf(markdown: String, part: Seq[ASTNode], idPrefix: String)(generatePart: => CharSequence): String = {
    val footnotesBefore = footnotes
    footnotes = new Footnotes(new ScalaDocFootnotes.Part(markdown, part), idPrefix)
    try {
      val notes = footnotes.referencedNotes.map { note =>
        val text = note.text.fold("")(generateHtml(markdown, _, markdownFlavourForTags))
        val backReferences = note.referenceIds.map(id => s"""<a href="#$id">&#8617;</a>""")
        (text +: backReferences).filter(_.nonEmpty).mkString(s"""<li id="${note.id}">""", " ", "</li>")
      }
      generatePart.toString +
        (if (notes.isEmpty) "" else notes.mkString("""<div class="footnotes"><hr><ol>""", "", "</ol></div>"))
    } finally {
      footnotes = footnotesBefore
    }
  }

  override def appendTagDescriptionText(buffer: StringBuilder, tag: ScDocTag): Unit = {
    lookupTag.get(tag) match {
      case Some((markdownNode, index)) =>
        val html = withFootnotesOf(markdown, Seq(markdownNode), idPrefix = s"tag${index + 1}-") {
          generateHtml(markdown, markdownNode, markdownFlavourForTags)
        }
        buffer.append(html)
      case None => ??? // TODO: this "should" be impossible, so it should throw an error, but it's technically possible
    }
  }

  override def appendDescriptionParts(buffer: StringBuilder, comment: ScDocComment): Boolean = {
    // TODO: This is wrong if `comment` is a wikidoc comment.
    val (markdown, markdownTree) =
      if (comment eq this.comment) (this.markdown, this.markdownTree)
      else ScalaDocContentGeneratorMarkdown.markdownData(comment)

    // Everything up to the first tag
    val children = markdownTree.getChildren.asScala
    val descriptionParts = children.takeWhile(_.getType != ScalaDocTagMarkerBlock.TAG_BLOCK).toList

    // No children, no HTML generated
    if (descriptionParts.isEmpty) return false

    val descriptionNode = new CompositeASTNode(MarkdownElementTypes.MARKDOWN_FILE, descriptionParts.asJava)

    val html = withFootnotesOf(markdown, descriptionParts, idPrefix = "") {
      val html = generateHtml(markdown, descriptionNode, markdownFlavour)
      html.subSequence(6, html.length - 7)
    }
    buffer.append(html)

    // Return true
    true
  }
}

object ScalaDocContentGeneratorMarkdown {
  private def tagBlocksIn(markdownTree: ASTNode): Seq[ASTNode] =
    markdownTree.getChildren.asScala.filter(_.getType == ScalaDocTagMarkerBlock.TAG_BLOCK).toSeq

  /** The text of the comment and its Markdown tree, which has footnotes if the Scaladoc of the comment renders them. */
  private def markdownData(comment: ScDocComment): (String, ASTNode) =
    ScalaDocFootnotes.markdownTreeOf(comment)
      .getOrElse(comment.getFirstChild.getUserData(ScaladocMarkdownParsing.MARKDOWN_DATA))

  /**
   * @param referenceIds the ids of the references to this note, in the order of the text
   * @param text         the paragraph of the definition, if it has one
   */
  private final case class Note(id: String, referenceIds: Seq[String], text: Option[ASTNode])

  /**
   * The footnotes of a part of a comment, which Scaladoc renders as flexmark does:
   * - the notes are numbered in the order of their last references, and a note without a reference is not shown
   * - references that directly follow each other are separated by a comma
   *
   * @param idPrefix makes the ids unique in the documentation of an element, because every part numbers its notes from 1
   */
  private final class Footnotes(part: ScalaDocFootnotes.Part, idPrefix: String) {
    import part.{labelOf, references}

    private val numberOfLabel: Map[String, Int] =
      references.map(labelOf).reverse.distinct.reverse.zipWithIndex.map { case (label, index) => label -> (index + 1) }.toMap

    private val idOfReference: Map[ASTNode, String] =
      references.groupBy(labelOf).flatMap { case (label, referencesToLabel) =>
        referencesToLabel.zipWithIndex.map { case (reference, index) =>
          reference -> (s"${idPrefix}fnref-${numberOfLabel(label)}" + (if (index == 0) "" else s"-$index"))
        }
      }

    private def noteId(number: Int): String = s"${idPrefix}fn-$number"

    val referencedNotes: Seq[Note] =
      numberOfLabel.toSeq.sortBy(_._2).map { case (label, number) =>
        Note(
          id = noteId(number),
          referenceIds = references.filter(labelOf(_) == label).map(idOfReference),
          text = part.definitionMarkers(label).getParent.getChildren.asScala.find(_.getType == MarkdownElementTypes.PARAGRAPH),
        )
      }

    /** The superscript number of the note that the reference links to, if the note is defined in this part. */
    def referenceHtml(reference: ASTNode): Option[String] = idOfReference.get(reference).map { id =>
      val number = numberOfLabel(labelOf(reference))
      val siblings = Option(reference.getParent).fold(Seq.empty[ASTNode])(_.getChildren.asScala.toSeq)
      val followsReference = siblings.lift(siblings.indexOf(reference) - 1).exists(_.getType == ScalaDocFootnotes.REFERENCE)

      (if (followsReference) "<sup>,</sup>" else "") +
        s"""<sup id="$id"><a href="#${noteId(number)}">$number</a></sup>"""
    }
  }

  private object Footnotes {
    val Empty: Footnotes = new Footnotes(new ScalaDocFootnotes.Part("", Seq.empty), "")
  }
}
