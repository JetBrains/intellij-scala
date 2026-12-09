package org.jetbrains.plugins.scala.lang.resolveSemanticDb.configurations

import org.jetbrains.plugins.scala.ScalaVersion
import org.jetbrains.plugins.scala.extensions.PathExt
import org.jetbrains.plugins.scala.lang.resolveSemanticDb.ReferenceComparisonTestBase.possibleStoreNames
import org.jetbrains.plugins.scala.lang.resolveSemanticDb.configurations.ReferenceComparisonTestConfig._
import org.jetbrains.plugins.scala.util.{ImportedScalaTestOptions, TestUtils}

import java.nio.file.{Files, Path, Paths}

abstract class ReferenceComparisonTestConfig(
  val testClassName: String,
  val testDataPathFolder: String,
  val scalaTargetVersion: ScalaVersion,
) {
  lazy val testClassPath: Path = testOutputDir / s"$testClassName.scala"

  lazy val sourcePath: Path = testDataBasePath / testDataPathFolder / "source"
  lazy val outPath: Path = testDataBasePath / testDataPathFolder / "out"

  private[resolveSemanticDb] lazy val sourcesByTest: Map[String, Seq[Source]] = {
    val stores = outPath.children().map(_.getFileName.toString).toSet
    val targets = sourcePath.children().filter(path => path.isDirectory || isSourceFile(path)).sorted
    targets.groupBy { path =>
      val name = path.getFileName.toString
      if (path.isDirectory) name else name.substring(0, name.lastIndexOf('.'))
    }.collect {
      case (name, entries) if possibleStoreNames(name).exists(stores) =>
        // A directory and its same-named sibling file share a SemanticDB store but are separate Vulpix targets.
        val sources = for {
          (target, targetIndex) <- entries.zipWithIndex
          (paths, stepIndex) <- compilationGroups(target).zipWithIndex
          source <- readGroup(paths, targetIndex, stepIndex)
        } yield source
        name -> sources
    }
  }

  private def readGroup(paths: Seq[Path], targetIndex: Int, stepIndex: Int): Seq[Source] = {
    val files = paths.map(path => sourcePath.relativize(path).systemIndependentPathString -> Files.readString(path))
    val options =
      try ImportedScalaTestOptions.compilerOptions(files.map(_._2))
      catch { case e: AssertionError => throw new AssertionError(s"${files.map(_._1).mkString(", ")}: ${e.getMessage}", e) }
    val step = CompilationStep(targetIndex, stepIndex, options)
    files.map { case (path, text) => Source(path, text, step) }
  }

  private[resolveSemanticDb] lazy val moduleNamesByStep: Map[CompilationStep, String] = {
    val steps = sourcesByTest.toSeq.sortBy(_._1).flatMap { case (_, files) => files.map(_.step) }
    steps.distinct.filterNot(_ == MainStep).zipWithIndex.map { case (step, index) => step -> s"step-$index" }.toMap
  }

  lazy val selfQualifiedName: String = getClass.getName.replace("$", "")
}

object ReferenceComparisonTestConfig {
  private[resolveSemanticDb] final case class Source(path: String, text: String, step: CompilationStep)

  // Light projects can reuse a module across cases that need the same settings at the same position.
  private[resolveSemanticDb] final case class CompilationStep(targetIndex: Int, stepIndex: Int, options: Seq[String]) {
    def dependsOn(other: CompilationStep): Boolean = targetIndex == other.targetIndex && stepIndex > other.stepIndex
  }
  private[resolveSemanticDb] val MainStep: CompilationStep = CompilationStep(0, 0, Seq.empty)

  private def isSourceFile(path: Path): Boolean = {
    val name = path.getFileName.toString
    path.isRegularFile && (name.endsWith(".scala") || name.endsWith(".java"))
  }

  private val Ordinal = """(\d+)""".r
  private val CompilerVersion = """c([\d.]+)""".r

  /** Returns the compiler invocations for one Vulpix target in execution order. A standalone file
   *  forms one group. In a directory, Java and Scala files with the same ordinal and compiler-version
   *  suffix compile together and contribute their `//> using options` directives in filename order.
   *
   *  For example, `Annot_1.java` and `Constants_1.java` compile together, then `Test_2.scala` can
   *  use both. Files without an ordinal compile before numbered groups. At the same ordinal, distinct
   *  compiler suffixes such as `_c3.0.0` and `_c3.1.0` form separate groups, ordered by version string.
   *
   *  Mirrors `dotty.tools.vulpix.ParallelTesting.SeparateCompilationSource.compilationGroups`.
   */
  private[resolveSemanticDb] def compilationGroups(target: Path): Seq[Seq[Path]] = {
    if (target.isRegularFile) return Seq(Seq(target))
    val files = target.children().filter(isSourceFile)
    val groups = files.groupBy { path =>
      val suffix = path.getFileName.toString.dropWhile(_ != '_').stripSuffix(".scala").stripSuffix(".java").split('_')
      val ordinal = suffix.collectFirst { case Ordinal(n) => n.toInt }.getOrElse(Int.MinValue)
      val compiler = suffix.collectFirst { case CompilerVersion(version) => version }.getOrElse("")
      (ordinal, compiler)
    }
    groups.toSeq.sortBy(_._1).map { case (_, group) => group.sorted }
  }

  private def testDataBasePath: Path =
    Paths.get(TestUtils.getTestDataPath, "lang", "resolveSemanticDb")

  private lazy val testOutputDir: Path =
    Paths.get(TestUtils.findCommunityRoot)
      .resolve("scala/scala-impl/test/org/jetbrains/plugins/scala/lang/resolveSemanticDb/generated")

  lazy val all: Seq[ReferenceComparisonTestConfig] = Seq(
    ReferenceComparisonTestConfig_Scala3_LTS,
    ReferenceComparisonTestConfig_Scala3_Newest
  )
}
