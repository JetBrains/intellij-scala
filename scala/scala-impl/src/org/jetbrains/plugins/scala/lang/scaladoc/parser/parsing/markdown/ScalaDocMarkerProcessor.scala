package org.jetbrains.plugins.scala.lang.scaladoc.parser.parsing.markdown

import org.intellij.markdown.flavours.commonmark.CommonMarkMarkerProcessor
import org.intellij.markdown.flavours.gfm.GFMMarkerProcessor
import org.intellij.markdown.flavours.gfm.table.GitHubTableMarkerProvider
import org.intellij.markdown.parser.constraints.{CommonMarkdownConstraints, MarkdownConstraints}
import org.intellij.markdown.parser.markerblocks.MarkerBlockProvider
import org.intellij.markdown.parser.markerblocks.providers._
import org.intellij.markdown.parser.{LookaheadText, MarkerProcessor, ProductionHolder}

import java.{util => ju}

class ScalaDocMarkerProcessor(productionHolder: ProductionHolder, constraints: CommonMarkdownConstraints, footnotes: Boolean = false)
  extends CommonMarkMarkerProcessor(productionHolder, constraints) {

  private val gfmProcessor = new GFMMarkerProcessor(productionHolder, constraints)

  private val markerBlockProviders: ju.List[MarkerBlockProvider[MarkerProcessor.StateInfo]] = {
    val providers = new ju.ArrayList[MarkerBlockProvider[MarkerProcessor.StateInfo]](ju.List.of(
      new HorizontalRuleProvider,
      new ScalaDocCodeFenceProvider,
      new ScalaDocTagMarkerBlockProvider,
      new SetextHeaderProvider,
      new BlockQuoteProvider,
      new ListMarkerProvider,
      new AtxHeaderProvider,
      new HtmlBlockProvider,
    ))
    // "[^label]: text" is not the definition of a link reference
    if (footnotes) providers.add(new ScalaDocFootnotes.DefinitionProvider(() => markerBlockProviders))
    providers.add(new LinkReferenceDefinitionProvider)

    // gfm
    providers.add(new GitHubTableMarkerProvider)
    providers
  }

  private val m = {
    val m = gfmProcessor.getClass.getDeclaredMethods.find(_.getName == "populateConstraintsTokens").get
    m.setAccessible(true)
    m
  }
  override def populateConstraintsTokens(pos: LookaheadText#Position, constraints: MarkdownConstraints, productionHolder: ProductionHolder): Unit =
    m.invoke(gfmProcessor, pos, constraints, productionHolder)

  override def getMarkerBlockProviders: ju.List[MarkerBlockProvider[MarkerProcessor.StateInfo]] = markerBlockProviders
}
