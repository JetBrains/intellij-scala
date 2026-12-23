package org.jetbrains.plugins.scala.lang.scaladoc.parser.parsing.markdown

import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.parser.constraints.MarkdownConstraints
import org.intellij.markdown.parser.markerblocks.impl.ParagraphMarkerBlock
import org.intellij.markdown.parser.markerblocks.{MarkerBlock, MarkerBlockImpl, MarkerBlockProvider}
import org.intellij.markdown.parser.sequentialparsers.{RangesListBuilder, SequentialParser, TokensCache}
import org.intellij.markdown.parser.{LookaheadText, MarkerProcessor, ProductionHolder}
import org.intellij.markdown.{IElementType, MarkdownElementType, MarkdownTokenTypes}
import org.jetbrains.plugins.scala.lang.scaladoc.parser.parsing.ScaladocMarkdownParsing
import org.jetbrains.plugins.scala.lang.scaladoc.psi.api.ScDocComment
import org.jetbrains.plugins.scala.project.{ProjectPsiElementExt, ScalaLanguageLevel}
import org.jetbrains.plugins.scala.{LatestScalaVersions, ScalaVersion}

import java.{util => ju}
import scala.jdk.CollectionConverters._
import kotlin.jvm.functions.Function2
import kotlin.ranges.IntRange

/**
 * Markdown footnotes of Scaladoc (SCL-26683): a reference `[^label]` and its definition `[^label]: text`.
 *
 * Scaladoc removes the indentation of the lines of a comment before it parses them, so a definition is its line
 * together with the lines that lazily continue its paragraph, and it cannot have further paragraphs.
 *
 * @see [[https://github.com/scala/scala3/pull/26878]]
 */
object ScalaDocFootnotes {
  /** `[^label]: text`, which consists of [[DEFINITION_MARKER]] and the paragraph of the text, if there is a text. */
  val DEFINITION: IElementType = new MarkdownElementType("FOOTNOTE_DEFINITION", false)

  /** `[^label]:` */
  val DEFINITION_MARKER: IElementType = new MarkdownElementType("FOOTNOTE_DEFINITION_MARKER", true)

  /** `[^label]`, whether a definition of the label exists or not. */
  val REFERENCE: IElementType = new MarkdownElementType("FOOTNOTE_REFERENCE", false)

  private val Scala_3_3_10_RC1 = LatestScalaVersions.Scala_3_3.withMinor("10-RC1")
  private val Scala_3_9_1_RC1  = LatestScalaVersions.Scala_3_9.withMinor("1-RC1")
  private val Scala_3_10_1_RC1 = LatestScalaVersions.Scala_3_10.withMinor("1-RC1")

  /** Whether the Scaladoc of this version renders footnotes. An earlier one shows them as they are written. */
  def areRenderedBy(scaladocVersion: ScalaVersion): Boolean =
    scaladocVersion.languageLevel match {
      case languageLevel if languageLevel.isScala2 => false
      case ScalaLanguageLevel.Scala_3_3            => scaladocVersion >= Scala_3_3_10_RC1
      case ScalaLanguageLevel.Scala_3_9            => scaladocVersion >= Scala_3_9_1_RC1
      case _                                       => scaladocVersion >= Scala_3_10_1_RC1
    }

  /** A quick check that saves parsing the footnotes of a text that has none. */
  def mayOccurIn(markdown: CharSequence): Boolean = markdown.toString.contains("[^")

  /**
   * The text of a Markdown comment and its tree with footnotes, if the Scaladoc of the comment renders footnotes.
   * The elements of a comment are built from a tree without them, see [[ScaladocMarkdownParsing.MARKDOWN_DATA]].
   * The version of Scaladoc is the one of the module of the comment, and is not known in a library.
   */
  def markdownTreeOf(comment: ScDocComment): Option[(String, ASTNode)] =
    Option(comment.getFirstChild)
      .flatMap(firstChild => Option(firstChild.getUserData(ScaladocMarkdownParsing.MARKDOWN_DATA)))
      .filter { case (markdown, _) =>
        mayOccurIn(markdown) && comment.scalaMinorVersion.forall(areRenderedBy)
      }
      .map { case (markdown, markdownTree) =>
        (markdown, markdownTree, ScaladocMarkdownParsing.parseMarkdown(markdown, footnotes = true))
      }
      .collect {
        // The tags of the comment are matched to their blocks by position
        case (markdown, markdownTree, withFootnotes) if tagBlocksIn(withFootnotes).sizeIs == tagBlocksIn(markdownTree).size =>
          (markdown, withFootnotes)
      }

  private def tagBlocksIn(markdownTree: ASTNode): Seq[ASTNode] =
    markdownTree.getChildren.asScala.filter(_.getType == ScalaDocTagMarkerBlock.TAG_BLOCK).toSeq

  /** The parts of a comment that have footnotes of their own: the description, and every tag. */
  def partsOf(markdown: CharSequence, markdownTree: ASTNode): Seq[Part] = {
    val (description, tags) = markdownTree.getChildren.asScala.toSeq.span(_.getType != ScalaDocTagMarkerBlock.TAG_BLOCK)
    (description +: tags.filter(_.getType == ScalaDocTagMarkerBlock.TAG_BLOCK).map(Seq(_))).map(new Part(markdown, _))
  }

  /**
   * The footnotes of a part of a comment, which Scaladoc resolves as flexmark does:
   * the first definition of a label counts, and labels are case-sensitive.
   */
  final class Part(markdown: CharSequence, nodes: Seq[ASTNode]) {
    private def nodesOf(tpe: IElementType): Seq[ASTNode] = {
      def nodesIn(node: ASTNode): Iterator[ASTNode] =
        Iterator(node).filter(_.getType == tpe) ++ node.getChildren.asScala.iterator.flatMap(nodesIn)

      nodes.flatMap(nodesIn)
    }

    def labelOf(markerOrReference: ASTNode): String =
      labelIn(markdown.subSequence(markerOrReference.getStartOffset, markerOrReference.getEndOffset))

    /** The [[DEFINITION_MARKER]] of the definition that counts for a label. */
    val definitionMarkers: Map[String, ASTNode] =
      nodesOf(DEFINITION_MARKER).reverseIterator.map(marker => labelOf(marker) -> marker).toMap

    /** The [[REFERENCE]] nodes whose label has a definition in this part, in the order of the text. */
    val references: Seq[ASTNode] =
      nodesOf(REFERENCE).filter(reference => definitionMarkers.contains(labelOf(reference)))
  }

  /** The label of [[DEFINITION_MARKER]] or [[REFERENCE]], which Scaladoc compares without surrounding whitespace. */
  def labelIn(markerOrReference: CharSequence): String = {
    val text = markerOrReference.toString
    text.substring(text.indexOf('^') + 1, text.lastIndexOf(']')).trim
  }

  /** The offset after `[^label]:` of a definition that starts in the line at `lineStart`, together with the offset of `[`. */
  private def definitionMarkerRange(text: CharSequence, lineStart: Int): Option[(Int, Int)] = {
    def isAt(offset: Int, char: Char): Boolean = offset < text.length && text.charAt(offset) == char

    var start = lineStart
    while (isAt(start, ' ') || isAt(start, '\t')) start += 1

    if (isAt(start, '[') && isAt(start + 1, '^')) {
      var end = start + 2
      while (end < text.length && !"[]\n".contains(text.charAt(end))) end += 1
      Option.when(isAt(end, ']') && isAt(end + 1, ':'))((start, end + 2))
    } else None
  }

  /**
   * A definition ends a paragraph, also the one of the definition before it.
   *
   * @param blockProviders the providers of all blocks, which tell whether a line ends the paragraph of a definition
   */
  final class DefinitionProvider(blockProviders: () => ju.List[MarkerBlockProvider[MarkerProcessor.StateInfo]])
    extends MarkerBlockProvider[MarkerProcessor.StateInfo] {

    private val interruptsParagraphOfDefinition: Function2[LookaheadText#Position, MarkdownConstraints, java.lang.Boolean] =
      (position, constraints) => blockProviders().stream().anyMatch(_.interruptsParagraph(position, constraints))

    override def createMarkerBlocks(
      position: LookaheadText#Position,
      productionHolder: ProductionHolder,
      stateInfo: MarkerProcessor.StateInfo
    ): ju.List[MarkerBlock] = {
      val constraints = stateInfo.getCurrentConstraints
      if (!MarkerBlockProvider.Companion.isStartOfLineWithConstraints(position, constraints)) return ju.List.of()

      val text = position.getOriginalText
      definitionMarkerRange(text, position.getOffset) match {
        case Some((markerStart, markerEnd)) =>
          val definition = new DefinitionMarkerBlock(constraints, productionHolder.mark())
          productionHolder.addProduction(ju.List.of(
            new SequentialParser.Node(new IntRange(markerStart, markerEnd), DEFINITION_MARKER)
          ))

          var textStart = markerEnd
          while (textStart < text.length && (text.charAt(textStart) == ' ' || text.charAt(textStart) == '\t')) textStart += 1

          if (textStart < text.length && text.charAt(textStart) != '\n') {
            // The paragraph of the text starts after the marker
            productionHolder.updatePosition(textStart)
            val paragraph = new ParagraphMarkerBlock(constraints, productionHolder.mark(), interruptsParagraphOfDefinition)
            productionHolder.updatePosition(position.getOffset)
            ju.List.of(definition, paragraph)
          } else {
            ju.List.of(definition)
          }
        case None => ju.List.of()
      }
    }

    override def interruptsParagraph(position: LookaheadText#Position, constraints: MarkdownConstraints): Boolean =
      definitionMarkerRange(position.getOriginalText, position.getOffset).isDefined
  }

  /** Contains the paragraph of the text, and ends together with it. */
  private final class DefinitionMarkerBlock(constraints: MarkdownConstraints, marker: ProductionHolder#Marker)
    extends MarkerBlockImpl(constraints, marker) {

    override def allowsSubBlocks(): Boolean = false

    override def isInterestingOffset(position: LookaheadText#Position): Boolean = true

    override protected def getDefaultAction: MarkerBlock.ClosingAction = MarkerBlock.ClosingAction.DONE

    override protected def calcNextInterestingOffset(position: LookaheadText#Position): Int =
      position.getNextLineOrEofOffset

    // This is only asked at the end of a line, and not while the paragraph of the text goes on
    override protected def doProcessToken(
      position: LookaheadText#Position,
      currentConstraints: MarkdownConstraints
    ): MarkerBlock.ProcessingResult =
      if (position.getOffsetInCurrentLine == -1) MarkerBlock.ProcessingResult.Companion.getDEFAULT
      else MarkerBlock.ProcessingResult.Companion.getCANCEL

    override def getDefaultNodeType: IElementType = DEFINITION
  }

  /**
   * Has to come after the parser of inline links, because `[^label](url)` is a link,
   * and before the parser of reference links, which would take `[^a][^b]` for one.
   */
  final class ReferenceParser extends SequentialParser {
    override def parse(tokens: TokensCache, rangesToGlue: ju.List[IntRange]): SequentialParser.ParsingResult = {
      val result = new SequentialParser.ParsingResultBuilder()
      val delegateIndices = new RangesListBuilder()
      var iterator: TokensCache#RangesListIterator = new tokens.RangesListIterator(rangesToGlue)

      // "[text][^label]" is a reference link, whether it resolves or not
      var endOfOtherBrackets = -1

      while (iterator.getType != null) {
        val closingBracket = if (iterator.getStart == endOfOtherBrackets) None else closingBracketOfReference(tokens, iterator)
        closingBracket match {
          case Some(closingBracket) =>
            result.withNode(new SequentialParser.Node(new IntRange(iterator.getIndex, closingBracket.getIndex + 1), REFERENCE))
            iterator = closingBracket.advance()
          case None =>
            if (iterator.getType == MarkdownTokenTypes.RBRACKET) endOfOtherBrackets = iterator.getEnd
            delegateIndices.put(iterator.getIndex)
            iterator = iterator.advance()
        }
      }

      result.withFurtherProcessing(delegateIndices.get())
    }

    private def closingBracketOfReference(
      tokens: TokensCache,
      openingBracket: TokensCache#RangesListIterator
    ): Option[TokensCache#RangesListIterator] =
      if (openingBracket.getType == MarkdownTokenTypes.LBRACKET && openingBracket.getLength == 1) {
        var iterator = openingBracket.advance()
        while (iterator.getType != null &&
          iterator.getType != MarkdownTokenTypes.RBRACKET &&
          iterator.getType != MarkdownTokenTypes.LBRACKET &&
          iterator.getType != MarkdownTokenTypes.EOL) {
          iterator = iterator.advance()
        }

        Option.when(iterator.getType == MarkdownTokenTypes.RBRACKET && iterator.getLength == 1) {
          tokens.getOriginalText.subSequence(openingBracket.getEnd, iterator.getStart).toString
        }.collect {
          case label if label.startsWith("^") && !label.drop(1).isBlank => iterator
        }
      } else None
  }
}
