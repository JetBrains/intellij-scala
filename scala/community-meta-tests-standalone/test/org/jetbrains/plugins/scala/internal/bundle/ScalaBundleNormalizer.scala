package org.jetbrains.plugins.scala.internal.bundle

import org.jetbrains.plugins.scala.util.CheckoutPaths
import org.jetbrains.plugins.scala.util.PathOperations.syntax._
import org.jetbrains.plugins.scala.util.internal.I18nBundleContent
import org.jetbrains.plugins.scala.util.internal.I18nBundleContent._

import java.nio.file.{Files, Path}
import java.util.Scanner
import java.util.regex.Pattern
import scala.util.Using

//noinspection ScalaUnusedSymbol
/**
 * Normalizes Community message bundles. For the shared workflow, see `docs/bundle-sorting.md` in the Community checkout.
 *
 * @see [[ScalaBundleGroupingTest]]
 * @see [[ScalaBundleCoverageTest]]
 */
object ScalaBundleNormalizer {

  trait ModuleInfoLike {
    def rootPath: Path
    def searcher: Searcher

    def srcPath: Path = rootPath / "src"
    def resourcesPath: Path = rootPath / "resources"
    def messagesPath: Path = resourcesPath / "messages"
  }

  case class ModuleInfo(
    override val rootPath: Path,
    override val searcher: Searcher = new Searcher
  ) extends ModuleInfoLike

  /**
   * @param rootPath                   path to the root of the module
   * @param bundleMessagesRelativePath path of bundle relative to `messages` folder
   * @param extraUsageModules          list of modules which might reference keys from the bundle<br>
   *                                   For example keys might be defined in play/resources/messages/ScalaPlay2Bundle.properties<br>
   *                                   but it has to be used from resources/META-INF/ultimateScala.xml<br>
   */
  case class ModuleWithBundleInfo(
    override val rootPath: Path,
    bundleMessagesRelativePath: String,
    extraUsageModules: Seq[ModuleInfo] = Nil,
    override val searcher: Searcher = new Searcher
  ) extends ModuleInfoLike {
    def bundleAbsolutePath: Path = (messagesPath / bundleMessagesRelativePath).normalize()
  }

  val communityDir: Path = CheckoutPaths.communityRoot(getClass)
  val scalaModDir: Path = communityDir / "scala"
  val sbtModDir: Path = communityDir / "sbt"
  val scalaImplDir: Path = scalaModDir / "scala-impl"
  val integrationDir: Path = scalaModDir / "integration"

  val allModuleInfos: Seq[ModuleWithBundleInfo] = Seq(
    ModuleWithBundleInfo(
      rootPath = communityDir / "bsp-builtin/bsp",
      bundleMessagesRelativePath = "ScalaBspBundle.properties",
    ),
    ModuleWithBundleInfo(
      rootPath = scalaImplDir,
      bundleMessagesRelativePath = "ScalaCodeInsightBundle.properties",
      extraUsageModules = Seq(
        ModuleInfo(scalaModDir / "codeInsight")
      )
    ),
    ModuleWithBundleInfo(
      rootPath = scalaModDir / "compile-server",
      bundleMessagesRelativePath = "ScalaCompileServerBundle.properties"
    ),
    ModuleWithBundleInfo(
      rootPath = scalaModDir / "compiler-highlighting",
      bundleMessagesRelativePath = "CompilerHighlightingBundle.properties",
      extraUsageModules = Seq(
        ModuleInfo(scalaModDir / "compiler-highlighting")
      )
    ),
    ModuleWithBundleInfo(
      rootPath = scalaModDir / "compiler-integration",
      bundleMessagesRelativePath = "CompilerIntegrationBundle.properties",
      extraUsageModules = Seq(
        ModuleInfo(scalaModDir / "compiler-integration")
      )
    ),
    ModuleWithBundleInfo(
      rootPath = scalaModDir / "compiler-integration-server-management",
      bundleMessagesRelativePath = "ServerManagementBundle.properties",
      extraUsageModules = Seq(
        ModuleInfo(scalaModDir / "compiler-integration-server-management")
      )
    ),
    ModuleWithBundleInfo(
      rootPath = scalaModDir / "compiler-jps",
      bundleMessagesRelativePath = "ScalaJpsBundle.properties",
    ),
    ModuleWithBundleInfo(
      rootPath = scalaModDir / "compiler-shared",
      bundleMessagesRelativePath = "ScalaCompileServerSharedBundle.properties",
    ),
    ModuleWithBundleInfo(
      rootPath = scalaModDir / "conversion",
      bundleMessagesRelativePath = "ScalaConversionBundle.properties",
    ),
    ModuleWithBundleInfo(
      rootPath = scalaModDir / "debugger",
      bundleMessagesRelativePath = "DebuggerBundle.properties"
    ),
    ModuleWithBundleInfo(
      rootPath = scalaModDir / "repl",
      bundleMessagesRelativePath = "ScalaReplBundle.properties"
    ),
    ModuleWithBundleInfo(
      rootPath = integrationDir / "devKit",
      bundleMessagesRelativePath = "ScalaDevkitBundle.properties",
    ),
    ModuleWithBundleInfo(
      rootPath = integrationDir / "gradle",
      bundleMessagesRelativePath = "ScalaGradleBundle.properties",
    ),
    ModuleWithBundleInfo(
      rootPath = integrationDir / "intellilang",
      bundleMessagesRelativePath = "ScalaIntellilangBundle.properties",
    ),
    ModuleWithBundleInfo(
      rootPath = integrationDir / "java-decompiler",
      bundleMessagesRelativePath = "ScalaJavaDecompilerBundle.properties",
    ),
    ModuleWithBundleInfo(
      rootPath = integrationDir / "i18n",
      bundleMessagesRelativePath = "ScalaI18nBundle.properties",
    ),
    ModuleWithBundleInfo(
      rootPath = sbtModDir / "sbt-core",
      bundleMessagesRelativePath = "SbtApiBundle.properties"
    ),
    ModuleWithBundleInfo(
      rootPath = sbtModDir / "sbt-impl",
      bundleMessagesRelativePath = "SbtBundle.properties"
    ),
    ModuleWithBundleInfo(
      rootPath = scalaImplDir,
      bundleMessagesRelativePath = "ScalaBundle.properties",
    ),
    ModuleWithBundleInfo(
      rootPath = scalaImplDir,
      bundleMessagesRelativePath = "ScalaDirectiveBundle.properties",
    ),
    ModuleWithBundleInfo(
      rootPath = scalaModDir / "scala-api",
      bundleMessagesRelativePath = "ScalaEditorBundle.properties",
      extraUsageModules = Seq(
        ModuleInfo(scalaImplDir),
        ModuleInfo(scalaModDir / "codeInsight"),
        ModuleInfo(scalaModDir / "scala-frontend"),
      )
    ),
    ModuleWithBundleInfo(
      rootPath = scalaImplDir,
      bundleMessagesRelativePath = "ScalaInspectionBundle.properties",
      extraUsageModules = Seq(
        ModuleInfo(integrationDir / "i18n")
      )
    ),
    ModuleWithBundleInfo(
      rootPath = scalaModDir / "scala-meta-impl",
      bundleMessagesRelativePath = "ScalaMetaBundle.properties"
    ),
    ModuleWithBundleInfo(
      rootPath = scalaModDir / "editor" / "shared",
      bundleMessagesRelativePath = "ScalaOptionsBundle.properties"
    ),
    ModuleWithBundleInfo(
      rootPath = scalaModDir / "scala-psi-api",
      bundleMessagesRelativePath = "ScalaParserBundle.properties",
      extraUsageModules = Seq(
        ModuleInfo(scalaModDir / "scala-psi-impl"),
      )
    ),
    ModuleWithBundleInfo(
      rootPath = scalaModDir / "scala-psi-impl",
      bundleMessagesRelativePath = "ScalaPsiBundle.properties",
    ),
    ModuleWithBundleInfo(
      rootPath = scalaModDir / "settings" / "shared",
      bundleMessagesRelativePath = "ScalaSettingsBundle.properties",
      extraUsageModules = Seq(
        ModuleInfo(scalaImplDir),
        ModuleInfo(scalaModDir / "scala-frontend"),
      )
    ),
    ModuleWithBundleInfo(
      rootPath = scalaModDir / "formatting" / "backend",
      bundleMessagesRelativePath = "ScalaFormattingBundle.properties",
      extraUsageModules = Seq(
        ModuleInfo(scalaImplDir),
      )
    ),
    ModuleWithBundleInfo(
      rootPath = scalaModDir / "structure-view",
      bundleMessagesRelativePath = "ScalaStructureViewBundle.properties"
    ),
    ModuleWithBundleInfo(
      rootPath = scalaModDir / "test-integration/testing-support",
      bundleMessagesRelativePath = "TestingSupportBundle.properties"
    ),
    ModuleWithBundleInfo(
      rootPath = scalaModDir / "test-integration/testing-support-munit",
      bundleMessagesRelativePath = "MUnitTestingSupportBundle.properties"
    ),
    ModuleWithBundleInfo(
      rootPath = scalaModDir / "worksheet",
      bundleMessagesRelativePath = "ScalaWorksheetBundle.properties",
    ),
    ModuleWithBundleInfo(
      rootPath = communityDir / "scala-cli",
      bundleMessagesRelativePath = "ScalaCliBundle.properties",
    ),
    ModuleWithBundleInfo(
      rootPath = scalaModDir / "structural-search",
      bundleMessagesRelativePath = "ScalaStructuralSearchBundle.properties",
    )
  )

  def main(args: Array[String]): Unit = {
    normalizeBundles(allModuleInfos)
    new ScalaBundleCoverageTest().testAllBundlesAreCovered()
  }

  def normalizeBundles(moduleInfos: Seq[ModuleWithBundleInfo]): Unit = for (moduleInfo <- moduleInfos) {
    val keyToFindings: Map[String, List[Finding]] =
      findKeyUsages(moduleInfo)

    val bundlePath = moduleInfo.bundleAbsolutePath
    println(s"Read bundle $bundlePath")
    val I18nBundleContent(entries) = read(bundlePath)
    val keyToAmountOfEntries = entries.groupBy(_.key).view.mapValues(_.size)

    def isEntryInInvalidPath(entry: Entry): Boolean =
      !keyToFindings.getOrElse(entry.key, Nil).exists(_.relativeFilepath == entry.path)

    println(s"Process unused and invalid entries...")
    var changed = 0
    val entriesWithPath =
      entries.map {
        case entry if entry.isUnused || isEntryInInvalidPath(entry) =>
          val newPath = keyToFindings
            .get(entry.key)
            .map(_.maxBy(f => keyToAmountOfEntries(f.key)))
            .fold(unusedPath)(_.relativeFilepath)
          if (entry.path != newPath)
            changed += 1
          entry.copy(path = newPath)
        case entry =>
          entry
      }
    println(s"$changed entries changed...")
    println(s"Write bundle $bundlePath")
    I18nBundleContent(entriesWithPath)
      .sortedByGroup
      .writeTo(bundlePath)
    println("Done.")
    println()
  }

  def findKeyUsages(
    moduleInfo: ModuleWithBundleInfo,
    scanModule: ModuleInfoLike => List[Finding] = findKeysInModule
  ): Map[String, List[Finding]] = {
    println(s"Find keys in ${moduleInfo.rootPath}")
    val findings = scanModule(moduleInfo)

    val findingsExtra = moduleInfo.extraUsageModules.flatMap { extraModuleInfo =>
      println(s"Find keys in extra module ${extraModuleInfo.rootPath}")
      scanModule(extraModuleInfo)
    }

    val findingsAll = findings ++ findingsExtra
    findingsAll.groupBy(_.key)
  }

  class Searcher {
    val pattern: Pattern =
      """(?:(?:(?:message|ErrMsg|nls)\s*\(\s*|groupPathKey=|groupKey=|key=)"(.+?)")|(?:<categoryKey>(.+?)</categoryKey>)""".r.pattern

    def search(path: Path): Seq[String] = {
      val result = Seq.newBuilder[String]
      Using(new Scanner(Files.newBufferedReader(path))) { scanner =>
        while (scanner.findWithinHorizon(pattern, 0) ne null) {
          val m = scanner.`match`()

          val g1 = m.group(1)
          val g =
            if (g1 != null) g1 // from message("blub")
            else m.group(2) // from <categoryKey>blub</categoryKey>
          assert(g != null)
          result += g
        }
      }

      result.result()
    }
  }

  case class Finding(relativeFilepath: String, key: String)(val absoluteFilepath: String)

  def findKeysInModule(module: ModuleInfoLike): List[Finding] =
    findKeysInDirectory(module.srcPath, module.searcher) ++
      findKeysInDirectory(module.resourcesPath, module.searcher)

  def findKeysInDirectory(root: Path, searcher: Searcher): List[Finding] =
    for (file <- allFilesIn(root).toList.sorted; key <- searcher.search(file)) yield {
      val absoluteFilepath = file.toString.replace('\\', '/')
      val relativeFilepath = absoluteFilepath.substring(root.toString.length).stripPrefix("/")
      Finding(relativeFilepath, key)(absoluteFilepath)
    }

  private def allFilesIn(file: Path): Iterator[Path] =
    if (!Files.exists(file)) Iterator()
    else if (!Files.isDirectory(file)) Iterator(file)
    else file.children().sorted.iterator.flatMap(allFilesIn)
}
