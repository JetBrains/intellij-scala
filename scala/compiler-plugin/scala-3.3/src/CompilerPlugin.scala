import CompilerPlugin.*
import dotty.tools.dotc.ast.tpd
import dotty.tools.dotc.core.Contexts.{Context, ctx}
import dotty.tools.dotc.core.Types.{SingletonType, Type, TypeRef}
import dotty.tools.dotc.plugins.{PluginPhase, StandardPlugin}
import dotty.tools.dotc.printing.PlainPrinter
import dotty.tools.dotc.printing.Texts.Text
import dotty.tools.dotc.report
import dotty.tools.dotc.typer.TyperPhase

import scala.annotation.nowarn
import scala.language.implicitConversions

// Compatible with 3.3+ but can in principle be cross-compiled for earlier versions
class CompilerPlugin extends StandardPlugin {
  override val name = "intellij-compiler-plugin"

  override val description = "IntelliJ compiler plugin"

  // ...(using Context) in 3.5, but we need to also be compatible with prior versions
  @nowarn("cat=deprecation")
  override def init(options: List[String]): List[PluginPhase] = List(new IntelliJTyper())
}

private object CompilerPlugin {
  // To identify the type messages (see UpdateCompilerGeneratedStateListener)
  private final val TypePrefix = "<type>"

  // To delimit the subsequent position text (see MessageRendering.messageAndPos)
  private final val TypeSuffix = "</type>"

  // Skip foo.SourceFile$package.bar (valid for compiler but not PSI)
  private val SourceFilePackage = """\.\w+\$package\.""".r

  private class IntelliJTyper extends PluginPhase {
    override def phaseName: String = "intellij-typer"

    // Only for "transparent inline" after the "typer" phase (but for any "inline" after the "inlining" phase)
    override def runsAfter = Set(TyperPhase.name)

    // Print types even if there are errors
    override def isRunnable(using Context): Boolean = true

    override def transformInlined(tree: tpd.Inlined)(using context: Context): tpd.Tree = {
      // Skip recursive inlining
      if (!tree.call.isEmpty && tree.source == context.compilationUnit.source) {
        // Use -Ytest-pickler to print canonical types (see PlainPrinter.homogenizedView)
        val printer = new TypePrinter(ctx.fresh.setSetting(SettingsCompat.settings.YtestPickler, true))
        // Handle possible ErrorType("Type mismatch"), e.g. val x: Foo = bar()
        // tpe is binary-incompatible with 3.2, but compiles
        val tpe = if (tree.tpe.isError) tree.expansion.tpe else tree.tpe
        val s = {
          val s = TextCompat.mkString(printer.toText(tpe), Int.MaxValue)
            .replace("<root>.this.", "_root_.")
            .replace("<empty>.this.", "_root_.")
            .replace("$.this.", ".")
          SourceFilePackage.replaceAllIn(s, ".")
        }
        // Echo doesn't require the -verbose option
        // Use -Yshow-suppressed-errors to print the type even if there's an error at the same position (see HideNonSensicalMessages)
        report.echo(TypePrefix + s + TypeSuffix, tree.srcPos)(using ctx.fresh.setSetting(SettingsCompat.settings.YshowSuppressedErrors, true))
      }
      super.transformInlined(tree)
    }

    // RefinedPrinter is impossible to customize because we cannot override super.super. methods
    class TypePrinter(ctx: Context) extends PlainPrinter(ctx) {
      override def toText(tp: Type): Text =
        homogenize(tp) match {
          case tp: TypeRef =>
            // Always print prefix (see PlainPrinter.printWithoutPrefix)
            // toTextPrefixOf(tp) is source-incompatible with 3.2, must be toTextPrefix(tp.prefix)
            toTextPrefixOf(tp) ~ selectionString(tp)
          case tp =>
            super.toText(tp)
        }

      override def toTextSingleton(tp: SingletonType): Text =
        // 123 rather than (123: Int)
        toTextRef(tp)
    }
  }
}
