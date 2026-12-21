package org.jetbrains.plugins.scala.semantic

import com.intellij.openapi.diff.impl.patch.{TextFilePatch, TextPatchBuilder, UnifiedDiffWriter}
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.vfs.VfsUtil
import org.jetbrains.plugins.scala.base.ScalaFixtureTestCase
import org.jetbrains.plugins.scala.extensions.inReadAction
import org.jetbrains.plugins.scala.lang.psi.api.ScalaFile
import org.jetbrains.plugins.scala.semantic.ElaborateCommand.{decompilerClassLoader, formatDiff}
import org.jetbrains.plugins.scala.settings.ScalaApplicationSettings
import org.jetbrains.plugins.scala.{BuildInfo, ScalaVersion}

import java.io.StringWriter
import java.nio.file.{Files, Path}

/**
 * Elaborates a given Scala source file, SCL-26370
 *
 * Usage: elaborate Example.scala
 *
 * Given Example.scala, generates:
 *   Example-compiler.scala
 *   Example-plugin.scala
 *   Example.diff
 *
 * @see tools/elaborate, sbt elaborate
 */
class ElaborateCommand extends ScalaFixtureTestCase {
  // Scala standard library version, for the compilation classpath
  // Must match org.jetbrains.plugins.scala.semantic.Decompiler.CompilerVersion. for the compiler classpath
  private final val LibraryVersion = ScalaVersion.fromString(BuildInfo.scala3Version)
    .getOrElse(throw new RuntimeException(s"Invalid Scala version: ${BuildInfo.scala3Version}"))

  // Set the exact version: it can be absent from the tested versions, e.g. when they include an RC
  injectedScalaVersion = LibraryVersion

  override protected def setUp(): Unit = {
    super.setUp()
    val settings = ScalaApplicationSettings.getInstance
    settings.PRECISE_TEXT = true
    settings.PRECISE_TEXT_FOR_TYPE_PARAMETERS = true
  }

  override def tearDown(): Unit = try {
    val settings = ScalaApplicationSettings.getInstance
    settings.PRECISE_TEXT = false
    settings.PRECISE_TEXT_FOR_TYPE_PARAMETERS = false
  } finally {
    super.tearDown()
  }

  // A test "main" method to start IntelliJ IDEA in headless mode
  // -Dsource.file: a source file to elaborate
  def testMain(): Unit = {
    val file = System.getProperty("source.file")
    if (file == null) {
      return // No-op if run as regular test
    }

    val path = Path.of(file)

    if (!Files.exists(path)) {
      System.err.println(s"Error: $file not found")
      System.exit(1)
    }

    val contents = Files.readString(path)

    val classpath =
      ModuleRootManager.getInstance(myFixture.getModule)
        .orderEntries.productionOnly.librariesOnly.classes.getRoots.toSeq
        .map(virtualFile => VfsUtil.getLocalFile(virtualFile).getPath)

    val sourceName = path.getFileName.toString.stripSuffix(".scala")
    val parentDirectory = Option(path.getParent).map(_.toString).getOrElse(".")

    println(s"Generating $sourceName-compiler.scala...")
    val decompiler = Decompiler(classpath :+ parentDirectory, decompilerClassLoader, fromTasty = false)
    val compilerText = decompiler.decompile(file, contents.getBytes.toIndexedSeq) + "\n"
    Files.writeString(Path.of(parentDirectory, s"$sourceName-compiler.scala"), compilerText)

    println(s"Generating $sourceName-plugin.scala...")
    val psiFile = myFixture.configureByText(file, contents).asInstanceOf[ScalaFile]
    val pluginText = inReadAction(ClassPrinter.textOf(psiFile.typeDefinitions.head, isScala3 = true)) + "\n"
    Files.writeString(Path.of(parentDirectory, s"$sourceName-plugin.scala"), compilerText)

    println(s"Generating $sourceName.diff...")
    val diff = formatDiff(s"$sourceName-compiler.scala", s"$sourceName-plugin.scala", compilerText, pluginText)
    Files.write(Path.of(parentDirectory, s"$sourceName.diff"), diff.getBytes)

    println("Done.")
  }
}

object ElaborateCommand {
  private lazy val decompilerClassLoader = Decompiler.classLoader(getClass.getClassLoader)

  private def formatDiff(name1: String, name2: String, text1: String, text2: String): String = {
    val patch = new TextFilePatch(null, "\n")
    patch.setBeforeName(name1)
    patch.setAfterName(name2)
    TextPatchBuilder.buildPatchHunks(text1, text2).forEach(patch.addHunk(_))

    val writer = new StringWriter()
    writer.append("--- ").append(name1).append('\n')
    writer.append("+++ ").append(name2).append('\n')
    UnifiedDiffWriter.writeHunk(writer, patch, "\n", "\n")
    writer.toString
  }
}
