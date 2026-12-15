package org.jetbrains.plugins.scala.lang.psi.impl

import com.intellij.lang.{LanguageParserDefinitions, PsiBuilder, PsiBuilderFactory}
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.text.StringUtil.convertLineSeparators
import com.intellij.psi.{LanguageFileViewProviders, PsiElement, PsiManager, SingleRootFileViewProvider}
import com.intellij.psi.impl.source.codeStyle.CodeEditUtil
import com.intellij.psi.impl.source.tree.TreeElement
import com.intellij.psi.tree.IFileElementType
import com.intellij.testFramework.LightVirtualFile
import org.jetbrains.plugins.scala.{Scala3Language, ScalaLanguage}
import org.jetbrains.plugins.scala.lang.parser.parsing.builder.{ScalaPsiBuilder, ScalaPsiBuilderFactory}
import org.jetbrains.plugins.scala.lang.psi.api.ScalaFile
import org.jetbrains.plugins.scala.project.ScalaFeatures

import scala.annotation.tailrec

private[impl] object ScalaSyntheticFile {
  val SyntheticFileKey: Key[true] = Key.create("SCALA_SYNTHETIC_FILE_KEY")

  def parse[R](
    project: Project,
    features: ScalaFeatures,
    fileContext: Option[PsiElement],
    text: String,
    trimText: Boolean,
    eventSystemEnabled: Boolean,
  )(parse: ScalaPsiBuilder => Any)(extract: (ScalaFile, String) => R): R = {
    val normalized = convertLineSeparators(text)
    val source = if (trimText) normalized.trim else normalized

    val language = if (features.isScala3) Scala3Language.INSTANCE else ScalaLanguage.INSTANCE
    val lightVirtualFile = new LightVirtualFile("dummy.scala", "")
    val fileViewProviderFactory = LanguageFileViewProviders.INSTANCE.forLanguage(language)

    val viewProvider =
      fileViewProviderFactory.createFileViewProvider(lightVirtualFile, language, PsiManager.getInstance(project), eventSystemEnabled)

    val scalaFile = new ScalaFileImpl(viewProvider)
    // Otherwise the view provider creates and parses a file of its own when asked for its PSI,
    // for example by a LocalSearchScope, and that file would not have these features.
    viewProvider match {
      case provider: SingleRootFileViewProvider => provider.forceCachedPsi(scalaFile)
      case _ =>
    }
    scalaFile.putUserData(SyntheticFileKey, true)

    val parserDefinition = LanguageParserDefinitions.INSTANCE.forLanguage(language)

    val chameleon = scalaFile.getTreeElement

    val delegate = PsiBuilderFactory.getInstance.createBuilder(
      project,
      chameleon,
      parserDefinition.createLexer(project),
      language,
      source
    )

    val scalaPsiBuilder = ScalaPsiBuilderFactory.create(delegate, features.isScala3, Some(features))
    val marker = scalaPsiBuilder.mark()
    parse(scalaPsiBuilder)
    advanceLexer(scalaPsiBuilder)(marker, parserDefinition.getFileNodeType)

    val first = scalaPsiBuilder.getTreeBuilt.getFirstChildNode.asInstanceOf[TreeElement]
    chameleon.getFirstChildNode

    if (first ne null) {
      val valueBefore = scalaFile.incrementModificationCounterOnSubtreeChange
      scalaFile.incrementModificationCounterOnSubtreeChange = false
      try chameleon.rawAddChildren(first) finally {
        scalaFile.incrementModificationCounterOnSubtreeChange = valueBefore
      }
    }

    val result = extract(scalaFile, source)
    CodeEditUtil.setNodeGeneratedRecursively(chameleon, true)
    ScalaFeatures.setAttachedScalaFeatures(scalaFile, features)
    fileContext.foreach(scalaFile.context = _)
    result
  }

  @tailrec
  private def advanceLexer(psiBuilder: PsiBuilder)(marker: PsiBuilder.Marker, fileNodeType: IFileElementType): Unit =
    if (psiBuilder.eof()) {
      marker.done(fileNodeType)
    } else {
      psiBuilder.advanceLexer()
      advanceLexer(psiBuilder)(marker, fileNodeType)
    }
}
