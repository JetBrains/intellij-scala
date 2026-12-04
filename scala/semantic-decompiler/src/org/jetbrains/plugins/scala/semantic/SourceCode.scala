// Copy of scala.quoted.runtime.impl.printers.SourceCode (3.7.4), adapted to the 3.8 SyntaxHighlight API

package org.jetbrains.plugins.scala.semantic

import scala.quoted.*
import runtime.impl.printers.*
import scala.annotation.{switch, tailrec}
import scala.util.matching.Regex

/** Printer for fully elaborated representation of the source code */
object SourceCode {

  def showTree(using Quotes)(tree: quotes.reflect.Tree)(syntaxHighlight: SyntaxHighlight, fullNames: Boolean): String =
    new SourceCodePrinter[quotes.type](syntaxHighlight, fullNames).printTree(tree).result()

  def showType(using Quotes)(tpe: quotes.reflect.TypeRepr)(syntaxHighlight: SyntaxHighlight, fullNames: Boolean): String =
    new SourceCodePrinter[quotes.type](syntaxHighlight, fullNames).printType(tpe)(using None).result()

  def showConstant(using Quotes)(const: quotes.reflect.Constant)(syntaxHighlight: SyntaxHighlight, fullNames: Boolean): String =
    new SourceCodePrinter[quotes.type](syntaxHighlight, fullNames).printConstant(const).result()

  def showSymbol(using Quotes)(symbol: quotes.reflect.Symbol)(syntaxHighlight: SyntaxHighlight): String =
    symbol.fullName

  def showFlags(using Quotes)(flags: quotes.reflect.Flags)(syntaxHighlight: SyntaxHighlight): String = {
    import quotes.reflect.*
    val flagList = List.newBuilder[String]
    if (flags.is(Flags.Abstract)) flagList += "abstract"
    if (flags.is(Flags.Artifact)) flagList += "artifact"
    if (flags.is(Flags.Case)) flagList += "case"
    if (flags.is(Flags.CaseAccessor)) flagList += "caseAccessor"
    if (flags.is(Flags.Contravariant)) flagList += "contravariant"
    if (flags.is(Flags.Covariant)) flagList += "covariant"
    if (flags.is(Flags.Deferred)) flagList += "deferred"
    if (flags.is(Flags.Enum)) flagList += "enum"
    if (flags.is(Flags.Erased)) flagList += "erased"
    if (flags.is(Flags.Exported)) flagList += "exported"
    if (flags.is(Flags.ExtensionMethod)) flagList += "extension"
    if (flags.is(Flags.FieldAccessor)) flagList += "accessor"
    if (flags.is(Flags.Final)) flagList += "final"
    if (flags.is(Flags.HasDefault)) flagList += "hasDefault"
    if (flags.is(Flags.Implicit)) flagList += "implicit"
    if (flags.is(Flags.Infix)) flagList += "infix"
    if (flags.is(Flags.Inline)) flagList += "inline"
    if (flags.is(Flags.JavaDefined)) flagList += "javaDefined"
    if (flags.is(Flags.JavaStatic)) flagList += "static"
    if (flags.is(Flags.Lazy)) flagList += "lazy"
    if (flags.is(Flags.Local)) flagList += "local"
    if (flags.is(Flags.Macro)) flagList += "macro"
    if (flags.is(Flags.Method)) flagList += "method"
    if (flags.is(Flags.Module)) flagList += "object"
    if (flags.is(Flags.Mutable)) flagList += "mutable"
    if (flags.is(Flags.NoInits)) flagList += "noInits"
    if (flags.is(Flags.Override)) flagList += "override"
    if (flags.is(Flags.Package)) flagList += "package"
    if (flags.is(Flags.Param)) flagList += "param"
    if (flags.is(Flags.ParamAccessor)) flagList += "paramAccessor"
    if (flags.is(Flags.Private)) flagList += "private"
    if (flags.is(Flags.PrivateLocal)) flagList += "private"
    if (flags.is(Flags.Protected)) flagList += "protected"
    if (flags.is(Flags.Scala2x)) flagList += "scala2x"
    if (flags.is(Flags.Sealed)) flagList += "sealed"
    if (flags.is(Flags.StableRealizable)) flagList += "stableRealizable"
    if (flags.is(Flags.Synthetic)) flagList += "synthetic"
    if (flags.is(Flags.Trait)) flagList += "trait"
    if (flags.is(Flags.Transparent)) flagList += "transparent"
    flagList.result().mkString("/*", " ", "*/")
  }

  private class SourceCodePrinter[Q <: Quotes & Singleton](syntaxHighlight: SyntaxHighlight, fullNames: Boolean)(using val quotes: Q) {
    import syntaxHighlight.*
    import quotes.reflect.*

    private val sb: StringBuilder = new StringBuilder

    private var indent: Int = 0
    private def indented(printIndented: => Unit): Unit = {
      indent += 1
      printIndented
      indent -= 1
    }

    private def inParens(body: => Unit): this.type = {
      this += "("
      body
      this += ")"
    }

    private def inSquare(body: => Unit): this.type = {
      this += "["
      body
      this += "]"
    }

    private def inBlock(body: => Unit): this.type = {
      this += " {"
      indented {
        this += lineBreak()
        body
      }
      this += lineBreak() += "}"
    }

    def result(): String = sb.result()

    private def lineBreak(): String = "\n" + ("  " * indent)
    private def doubleLineBreak(): String = "\n\n" + ("  " * indent)

    def printTree(tree: Tree, containingClass: Option[ClassDef] = None)(using elideThis: Option[Symbol] = None): this.type = tree match {
      case PackageObject(body)=>
        printTree(body) // Print package object

      case PackageClause(Ident(name), (inner @ PackageClause(_, _)) :: Nil) if name != "<empty>" && PackageObject.unapply(inner).isEmpty =>
        // print inner package as `package outer.inner { ... }`
        printTree(inner)

      case tree @ PackageClause(name, stats) =>
        val stats1 = stats.collect {
          case stat: PackageClause => stat
          case stat: Definition if !stat.symbol.flags.is(Flags.Synthetic) && !(stat.symbol.flags.is(Flags.Module) && stat.symbol.flags.is(Flags.Lazy)) => stat
          case stat: Import if !fullNames => stat
          case stat: Export => stat
        }
        name match {
          case Ident("<empty>") =>
            printTrees(stats1, "\n" + lineBreak())
          case _ =>
            this += "package "
            printType(name.tpe)
            this += "\n\n"
            printTrees(stats1, "\n" + lineBreak())
        }

      case Import(expr, selectors) =>
        this += "import "
        printTree(expr)
        this += "."
        printSelectors(selectors)

      case Export(expr, selectors) =>
        this += "export "
        printTree(expr)
        this += "."
        printSelectors(selectors)

      case cdef @ ClassDef(name, constr @ DefDef(_, paramss, _, _), parents, self, stats) =>
        val isAnonymous = name == "$anon"
        def isValueClass = cdef.symbol.typeRef.derivesFrom(defn.AnyValClass)

        printDefAnnotations(cdef)

        val flags = cdef.symbol.flags
        if (cdef.symbol.flags.is(Flags.Override) || cdef.symbol.allOverriddenSymbols.nonEmpty) this += highlightKeyword("override ")
        printProtectedOrPrivate(cdef)
        if ((if (flags.is(Flags.Module)) cdef.symbol.companionModule else cdef.symbol).flags.is(Flags.Implicit)) this += highlightKeyword("implicit ")
        if (flags.is(Flags.Final) && !flags.is(Flags.Module) && !isAnonymous && !isValueClass) this += highlightKeyword("final ")
        if (flags.is(Flags.Sealed)) this += highlightKeyword("sealed ")
        if (flags.is(Flags.Open)) this += highlightKeyword("open ")
        if (flags.is(Flags.Abstract)) this += highlightKeyword("abstract ")
        if (flags.is(Flags.Transparent)) this += highlightKeyword("transparent ")
        if (flags.is(Flags.Opaque)) this += highlightKeyword("opaque ")
        if (flags.is(Flags.Case)) this += highlightKeyword("case ")

        if (name == "package$") {
          this += highlightKeyword("package object ") += highlightType(cdef.symbol.owner.name.stripSuffix("$"))
        }
        else if (flags.is(Flags.Module)) this += highlightKeyword("object ") += highlightType(quoted(name.stripSuffix("$")))
        else if (flags.is(Flags.Trait)) this += highlightKeyword("trait ") += highlightType(quoted(name))
        else if (isAnonymous) ()
        else this += highlightKeyword("class ") += highlightType(quoted(name))

        if (!flags.is(Flags.Module)) {
          val contextBounds: List[ValDef] = paramss.flatMap {
            case TermParamClause(params) => params.collect { case ContextBound(param) => param }
            case TypeParamClause(_) => Seq.empty
          }
          var n = 1
          var modifiersPrinted = false
          for paramClause <- paramss do
            paramClause match {
              case TermParamClause(params) =>
                if (!modifiersPrinted && (constr.symbol.flags.is(Flags.Private) || constr.symbol.flags.is(Flags.Protected) || constr.symbol.privateWithin.isDefined || constr.symbol.protectedWithin.isDefined)) {
                  this += " "
                  printProtectedOrPrivate(constr)
                  modifiersPrinted = true
                }
                if (params.nonEmpty || flags.is(Flags.Case) || modifiersPrinted) printMethdArgsDefs(params, n, contextBounds, Some(cdef))
                n += params.length
              case TypeParamClause(params) =>
                printTargsDefs(stats.collect { case targ: TypeDef => targ  }.filter(_.symbol.isTypeParam).zip(params), contextBounds)
            }
        }

        val parents1 = parents.filter {
          case Apply(Select(New(tpt), _), _) => tpt.tpe.typeSymbol != Symbol.requiredClass("java.lang.Object")
          case TypeSelect(Select(Ident("_root_"), "scala"), "Product") if flags.is(Flags.Case) => false
          case TypeSelect(Select(Ident("_root_"), "scala"), "Serializable") if flags.is(Flags.Case) => false
          case tpt: TypeTree =>
            val symbol = tpt.tpe.typeSymbol
            symbol != Symbol.requiredClass("java.lang.Object") &&
              !(flags.is(Flags.Case) && (symbol == Symbol.requiredClass("scala.deriving.Mirror.Product") || symbol == Symbol.requiredClass("scala.deriving.Mirror.Singleton"))) &&
              !(flags.is(Flags.Module) && (symbol == Symbol.requiredClass("scala.deriving.Mirror.Product") || symbol == Symbol.requiredClass("scala.deriving.Mirror.Sum")))
          case _ => true
        }
        if (isAnonymous)
          this += highlightKeyword("new ")
        else if (parents1.nonEmpty)
          this += highlightKeyword(" extends ")

        def printParent(parent: Tree /* Term | TypeTree */, needEmptyParens: Boolean = false): Unit = parent match {
          case parent: TypeTree =>
            printTypeTree(parent)(using Some(cdef.symbol))
          case TypeApply(fun, targs) =>
            printParent(fun)
          case Apply(fun, args) =>
            fun match {
              case Apply(_, _) => printParent(fun, true)
              case _ => printParent(fun)
            }
            if (args.nonEmpty || needEmptyParens)
              inParens {
                if (args.nonEmpty) {
                  fun.tpe.widen match {
                    case mt: MethodType if mt.isImplicit => this += "using "
                    case _ =>
                  }
                }
                printTrees(args, ", ")(using Some(cdef.symbol))
              }
          case Select(newTree: New, _) =>
            printType(newTree.tpe)(using Some(cdef.symbol))
          case parent: Term =>
            cannotBeShownAsSource(parent.show(using Printer.TreeStructure))
        }

        @tailrec
        def printSeparated(list: List[Tree /* Term | TypeTree */]): Unit = list match {
          case Nil =>
          case x :: Nil => printParent(x)
          case x :: xs =>
            printParent(x)
            this += highlightKeyword(", ")
            printSeparated(xs)
        }
        printSeparated(parents1)

        def keepDefinition(d: Definition): Boolean = {
          val flags = d.symbol.flags
          def isUndecompilableCaseClassMethod: Boolean = {
            // Currently the compiler does not allow overriding some of the methods generated for case classes
            d.symbol.flags.is(Flags.Synthetic) &&
            (d match {
              case DefDef("apply" | "unapply" | "writeReplace", _, _, _) if d.symbol.owner.flags.is(Flags.Module) => true
              case DefDef(n, _, _, _) if d.symbol.owner.flags.is(Flags.Case) =>
                n == "copy" ||
                n.matches("copy\\$default\\$[1-9][0-9]*") || // default parameters for the copy method
                n.matches("_[1-9][0-9]*") || // Getters from Product
                n == "productElementName"
              case _ => false
            })
          }
          def isInnerModuleObject = d.symbol.flags.is(Flags.Lazy) && d.symbol.flags.is(Flags.Module)
          def isDefaultParameter = d.symbol.name.contains("$default$")
          def isImplicitClassConversion = d.symbol.isDefDef && d.symbol.flags.is(Flags.Implicit) && d.symbol.flags.is(Flags.Final) &&
            d.symbol.owner.declaredType(d.name).exists(tdef => tdef.isClassDef && tdef.flags.is(Flags.Implicit))
          !flags.is(Flags.Synthetic) && !flags.is(Flags.Param) && !flags.is(Flags.ParamAccessor) && !flags.is(Flags.FieldAccessor) && !isUndecompilableCaseClassMethod && !isInnerModuleObject && !isDefaultParameter && !isImplicitClassConversion
        }
        val stats1 = stats.collect {
          case stat: Definition if keepDefinition(stat) => stat
          case stat: Import if !fullNames => stat
          case stat: Export => stat
          case stat: Term => stat
        }

        def printBody(printSelf: Boolean) = {
          this += " {"
          indented {
            if (printSelf) {
              val Some(ValDef(name, tpt, _)) = self: @unchecked
              if (tpt.symbol != cdef.symbol) indented {
                val name1 = if (name == "_") "this" else name
                this += " " += highlightDefinition(name1) += ": "
                printTypeTree(tpt)(using Some(cdef.symbol))
                this += " =>"
              }
            }
            this += lineBreak()
            printTrees(stats1, "\n" + lineBreak(), Some(cdef))
          }
          this += lineBreak() += "}"
        }
        self match {
          case Some(ValDef(_, Singleton(_), _)) =>
            if (stats1.nonEmpty)
              printBody(printSelf = false)
          case Some(ValDef(_, _, _)) =>
            printBody(printSelf = true)
          case _ =>
            if (stats1.nonEmpty)
              printBody(printSelf = false)
            else if (isAnonymous)
              this += " {}"
        }
        this

      case tdef @ TypeDef(name, rhs) =>
        printDefAnnotations(tdef)
        if (tdef.symbol.flags.is(Flags.Override) || tdef.symbol.allOverriddenSymbols.nonEmpty) this += highlightKeyword("override ")
        printProtectedOrPrivate(tdef)
        if (tdef.symbol.flags.is(Flags.Final)) this += highlightKeyword("final ")
        this += highlightKeyword("type ")
        printTargDef((tdef, tdef), isMember = true)

      case vdef @ ValDef(name, tpt, rhs) =>
        printDefAnnotations(vdef)

        val flags = vdef.symbol.flags
        if (flags.is(Flags.Override) || vdef.symbol.allOverriddenSymbols.nonEmpty) this += highlightKeyword("override ")
        printProtectedOrPrivate(vdef)
        if (flags.is(Flags.Implicit)) this += highlightKeyword("implicit ")
        if (flags.is(Flags.Final) && !flags.is(Flags.Module)) this += highlightKeyword("final ")

        if (flags.is(Flags.Lazy)) this += highlightKeyword("lazy ")
        if (vdef.symbol.flags.is(Flags.Mutable)) this += highlightKeyword("var ")
        else this += highlightKeyword("val ")

        val name1 = splicedName(vdef.symbol).getOrElse(name)
        this += highlightDefinition(name1)
        this += (if (dotty.tools.dotc.util.Chars.isOperatorPart(sb.last)) " : " else ": ")
        printTypeTree(tpt)
        rhs match {
          case Some(tree) =>
            this += " = "
            if (vdef.symbol.owner.isDefDef || vdef.symbol.owner.isValDef)
              printTree(tree)
            else
              tree match {
                case Block(statements, _) if statements.nonEmpty && (statements match { case List(ClassDef("$anon", _, _, _, _)) => false; case _ => true }) && !statements.forall { case Import(_, _) => true; case _ => false } =>
                  printTree(tree)
                case _ => indented {
                  this += lineBreak()
                  printTree(tree)
                }
              }
          case None =>
        }
        this

      case While(cond, body) =>
        (cond, body) match {
          case (Block(Block(Nil, body1) :: Nil, Block(Nil, cond1)), Literal(UnitConstant())) =>
            this += highlightKeyword("do ")
            printTree(body1) += highlightKeyword(" while ")
            inParens(printTree(cond1))
          case _ =>
            this += highlightKeyword("while ")
            inParens(printTree(cond)) += " "
            printTree(body)
        }

      case ddef @ DefDef(name, paramss, tpt, rhs) =>
        printDefAnnotations(ddef)

        val isConstructor = name == "<init>"

        val flags = ddef.symbol.flags
        if (flags.is(Flags.Abstract)) this += highlightKeyword("abstract ")
        if (flags.is(Flags.Override) || (!isConstructor && ddef.symbol.allOverriddenSymbols.nonEmpty)) this += highlightKeyword("override ")
        printProtectedOrPrivate(ddef)
        if (flags.is(Flags.Implicit)) this += highlightKeyword("implicit ")
        if (flags.is(Flags.Final) && !flags.is(Flags.Module)) this += highlightKeyword("final ")
        if (flags.is(Flags.Inline)) this += highlightKeyword("inline ")

        val name1: String = if (isConstructor) "this" else quoted(splicedName(ddef.symbol).getOrElse(name))
        this += highlightKeyword("def ") += highlightDefinition(name1)
        val contextBounds: List[ValDef] = paramss.flatMap {
          case TermParamClause(params) => params.collect { case ContextBound(param) => param }
          case TypeParamClause(_) => Seq.empty
        }
        var n = 1
        for clause <-  paramss do
          clause match {
            case TermParamClause(params) => printMethdArgsDefs(params, n, contextBounds, containingClass); n += params.length
            case TypeParamClause(params) => if (!isConstructor) printTargsDefs(params.zip(params), contextBounds)
          }
        if (!isConstructor) {
          this += (if (dotty.tools.dotc.util.Chars.isOperatorPart(sb.last)) " : " else ": ")
          printTypeTree(tpt)
        }
        rhs match {
          case Some(tree) =>
            this += " = "
            if (ddef.symbol.owner.isDefDef || ddef.symbol.owner.isValDef)
              printTree(tree)
            else
              tree match {
                case Block(init :+ (last: Term), Literal(UnitConstant())) if isConstructor => indented {
                  this += lineBreak()
                  printTree(Block(init, last))
                }
                case Block(statements, _) if statements.nonEmpty && (statements match { case List(ClassDef("$anon", _, _, _, _)) => false; case _ => true }) && !statements.forall { case Import(_, _) => true; case _ => false } =>
                  printTree(tree)
                case _ => indented {
                  this += lineBreak()
                  printTree(tree)
                }
              }
          case None =>
        }
        this

      case Wildcard() =>
        this += "_"

      case tree: Ident =>
       if (tree.name.startsWith("evidence$")) {
          tree.tpe.widen match {
            case AppliedType(tycon, List(arg)) => this += decapitalize(tycon.typeSymbol.name) + "$" + arg.typeSymbol.name + "$0"
            case _ => printType(tree.tpe)
          }
        } else {
          splicedName(tree.symbol) match {
            case Some(name) => name match {
              case WildcardName() =>
                this += "_: "
                printType(tree.tpe.widen.dealiasDeep)
              case s => this += quoted(s)
            }
            case _ => printType(tree.tpe)
          }
        }

      case Select(qual, name) =>
        printQualTree(qual)
        if (name != "<init>" && name != "package")
          this += "." += quoted(name)
        this

      case Literal(const) =>
        printConstant(const)

      case This(id) =>
        id match {
          case Some(name) if name != "$anon" =>
            this += name.stripSuffix("$") += "."
          case _ =>
        }
        this += "this"

      case tree: New =>
        this += "new "
        printType(tree.tpe)

      case NamedArg(name, arg) =>
        this += quoted(name) += " = "
        printTree(arg)

      case SpecialOp("throw", expr :: Nil) =>
        this += "throw "
        printTree(expr)

      case Apply(fn, args) if fn.symbol == Symbol.requiredMethod("scala.quoted.runtime.quote") =>
        args.head match {
          case Block(stats, expr) =>
            this += "'{"
            indented {
              this += lineBreak()
              printFlatBlock(stats, expr)
            }
            this += lineBreak() += "}"
          case _ =>
            this += "'{"
            printTree(args.head)
            this += "}"
        }

      case Apply(fn, arg :: Nil) if fn.symbol == Symbol.requiredMethod("scala.quoted.runtime.splice") =>
        this += "${"
        printTree(arg)
        this += "}"

      case Apply(fn, args) =>
        var argsPrefix = ""
        fn match {
          case Select(This(_), "<init>") | TypeApply(Select(This(_), "<init>"), _) => this += "this" // call to constructor inside a constructor
          case Select(qual, "apply") =>
            if qual.tpe.widen.isContextFunctionType then
              argsPrefix += "using "
            if qual.tpe.isErasedFunctionType then
              argsPrefix += "erased "
            printQualTree(fn)
          case _ => printQualTree(fn)
        }
        val args1 = args match {
          case init :+ Typed(Repeated(Nil, _), _) => init // drop empty var args at the end
          case _ => args
        }
        val args2 = args1.filter(!_.symbol.name.contains("$default$"))
        fn.tpe.widen match {
          case mt: MethodType if mt.isImplicit && args2.nonEmpty =>
            argsPrefix += "using "
          case _ =>
        }

        inParens {
          this += argsPrefix
          printTrees(args2, ", ")
        }

      case TypeApply(fn, args) =>
        printQualTree(fn)
        fn match {
          case Select(New(Applied(_, _)), "<init>") =>
            // type bounds already printed in `fn`
            this
          case _ =>
            inSquare(printTrees(args, ", "))
        }

      case Super(qual, idOpt) =>
        qual match {
          case This(Some(name)) => this += quoted(name) += "."
          case This(None) =>
        }
        this += "super"
        for (id <- idOpt)
          inSquare(this += quoted(id))
        this

      case Typed(term, tpt) =>
        tpt.tpe match {
          case Types.Repeated(_) =>
            printTree(term)
            term match {
              case Repeated(_, _) | Inlined(None, Nil, Repeated(_, _))  => this
              case _ => this += ": " += highlightType("_*")
            }
          case _ => tpt match {
            case Inferred() =>
              printTree(term)
            case _ =>
              inParens {
                term match {
                  case Ident(WildcardName()) => this += "_"
                  case _ => printTree(term)
                }
                this += (if (dotty.tools.dotc.util.Chars.isOperatorPart(sb.last)) " : " else ": ")
                def printTypeOrAnnots(tpe: TypeRepr): Unit = tpe match {
                  case AnnotatedType(tp, annot) if tp == term.tpe =>
                    printAnnotation(annot)
                  case AnnotatedType(tp, annot) =>
                    printTypeOrAnnots(tp)
                    this += " "
                    printAnnotation(annot)
                  case tpe =>
                    printType(tpe)
                }
                tpt match {
                  case Inferred() =>
                    printTypeOrAnnots(tpt.tpe.dealiasDeep)
                  case _ =>
                    printTypeTree(tpt)
                }
              }
          }
        }

      case Assign(lhs, rhs) =>
        printTree(lhs)
        this += " = "
        printTree(rhs)

      // Pattern matching anonymous function
      case Lambda(List(ValDef("x$1", _, _)), Match(Typed(Ident("x$1"), _), cases)) =>
        this += "{"
        indented {
          this += lineBreak()
          printCases(cases, lineBreak())
        }
        this += lineBreak() += "}"

      case tree @ Lambda(params, body) =>  // must come before `Block`
        val wildcards = params.nonEmpty && params.forall {
          case ValDef(name, _, _) if WildcardName.matches(name) => true
          case _ => false
        }
        if (!wildcards) {
          printLambdaArgsDefs(params)
          this += (if tree.tpe.isContextFunctionType then " ?=> " else  " => ")
        }
        printTree(body)

      case Block(stats0, expr) => stats0 match {
        case List(td @ ClassDef("$anon", _, _, _, _)) =>
          printTree(td)
        case _ =>
          val stats = stats0.filter {
            case tree: ValDef => !tree.symbol.flags.is(Flags.Module)
            case Import(_, _) => !fullNames
            case _ => true
          }
          printFlatBlock(stats, expr)
      }

      case Inlined(_, bindings, expansion) =>
//        printFlatBlock(bindings, expansion)
        this += "???"

      case If(cond, thenp, elsep) =>
        this += highlightKeyword("if ")
        inParens(printTree(cond))
        this += " "
        printTree(thenp)
        elsep match {
          case Literal(UnitConstant()) =>
            this
          case _ =>
            this+= highlightKeyword(" else ")
            printTree(elsep)
        }

      case Match(selector, cases) =>
        printQualTree(selector)
        this += highlightKeyword(" match")
        inBlock(printCases(cases, lineBreak()))

      case SummonFrom(cases) =>
        this += highlightKeyword("summonFrom ")
        inBlock(printCases(cases, lineBreak()))

      case Try(body, cases, finallyOpt) =>
        this += highlightKeyword("try ")
        printTree(body)
        if (cases.nonEmpty) {
          this += highlightKeyword(" catch")
          inBlock(printCases(cases, lineBreak()))
        }
        finallyOpt match {
          case Some(t) =>
            this += highlightKeyword(" finally ")
            printTree(t)
          case None =>
            this
        }

      case Return(expr, from) =>
        expr match {
          case Literal(UnitConstant()) =>
            this += "return"
          case _ =>
            this += "return "
            printTree(expr)
        }

      case Repeated(elems, _) =>
        printTrees(elems, ", ")

      case tree @ TypeBoundsTree(_, _) =>
        this += "?"
        printBoundsTree(tree)

      case tpt: WildcardTypeTree =>
        printType(tpt.tpe)

      case tpt: TypeTree =>
        printTypeTree(tpt)

      case Closure(meth, _) =>
        printTree(meth)

      case _:TypedOrTest | _:Unapply | _:Alternatives | _:Bind =>
        printPattern(tree)

      case tree: CaseDef =>
        printCaseDef(tree)

      case _ =>
        cannotBeShownAsSource(tree.show(using Printer.TreeStructure))

    }

    private def printQualTree(tree: Tree): this.type = tree match {
      case _: If | _: Match | _: While | _: Try | _: Return | Ident(WildcardName()) =>
        this += "("
        printTree(tree)
        this += ")"
      case _ => printTree(tree)
    }

    private def flatBlock(stats: List[Statement], expr: Term): (List[Statement], Term) = {
      val flatStats = List.newBuilder[Statement]
      def extractFlatStats(stat: Statement): Unit = stat match {
        case Lambda(_, _) =>   // must come before `Block`
          flatStats += stat
        case Block(stats1, expr1) =>
          val it = stats1.iterator
          while (it.hasNext)
            extractFlatStats(it.next())
          extractFlatStats(expr1)
//        case Inlined(_, bindings, expansion) =>
//          val it = bindings.iterator
//          while (it.hasNext)
//            extractFlatStats(it.next())
//          extractFlatStats(expansion)
        case Literal(UnitConstant()) => // ignore
        case stat => flatStats += stat
      }
      @tailrec
      def extractFlatExpr(term: Term): Term = term match {
        case Lambda(_, _) =>   // must come before `Block`
          term
        case Block(stats1, expr1) =>
          val it = stats1.iterator
          while (it.hasNext)
            extractFlatStats(it.next())
          extractFlatExpr(expr1)
//        case Inlined(_, bindings, expansion) =>
//          val it = bindings.iterator
//          while (it.hasNext)
//            extractFlatStats(it.next())
//          extractFlatExpr(expansion)
        case term => term
      }
      val it = stats.iterator
      while (it.hasNext)
        extractFlatStats(it.next())
      val flatExpr = extractFlatExpr(expr)
      (flatStats.result(), flatExpr)
    }

    private def printFlatBlock(stats: List[Statement], expr: Term)(using elideThis: Option[Symbol]): this.type = {
      val (stats1, expr1) = flatBlock(stats, expr)
      val splicedTypeAnnot = Symbol.requiredClass("scala.quoted.runtime.SplicedType").primaryConstructor
      val stats2 = stats1.filter {
        case tree: TypeDef => !tree.symbol.hasAnnotation(splicedTypeAnnot)
        case _ => true
      }
      val expr2 = expr1 match {
        case Typed(expr, _) => expr
        case expr => expr
      }
      val statsAreSingleExpr = stats2 match {
        case List(_: Term) => true
        case _ => false
      }
      val exprIsUnit = expr2 match {
        case Literal(UnitConstant()) => true
        case _ => false
      }
      if (stats2.isEmpty) {
        printTree(expr2)
      } else if (statsAreSingleExpr && exprIsUnit) {
        printTree(stats2.head)
      } else {
        this += "{"
        indented {
          if (exprIsUnit)
            printStats(stats2.init, stats2.last)
          else
            printStats(stats2, expr2)
        }
        this += lineBreak() += "}"
      }
    }

    private def printStats(stats: List[Tree], expr: Tree)(using eliseThis: Option[Symbol]): Unit = {
      def printSeparator(next: Tree): Unit = {
        // Avoid accidental application of opening `{` on next line with a double break
        @tailrec
        def rec(next: Tree): Unit = next match {
          case Lambda(_, _) => this += lineBreak()
          case Block(stats, _) if stats.nonEmpty => this += doubleLineBreak()
//          case Inlined(_, bindings, _) if bindings.nonEmpty => this += doubleLineBreak()
          case Select(qual, _) => rec(qual)
          case Apply(fn, _) => rec(fn)
          case TypeApply(fn, _) => rec(fn)
          case Typed(_, _) => this += doubleLineBreak()
          case _ => this += lineBreak()
        }
        next match {
          case term: Term =>
            flatBlock(Nil, term) match {
              case (next :: _, _) => rec(next)
              case (Nil, next) => rec(next)
            }
          case _ => this += lineBreak()
        }
      }
      @tailrec
      def printSeparated(list: List[Tree]): Unit = list match {
        case Nil =>
          printTree(expr)
        case x :: xs =>
          printTree(x)
          printSeparator(if (xs.isEmpty) expr else xs.head)
          printSeparated(xs)
      }

      this += lineBreak()
      printSeparated(stats)
    }

    private def printList[T](xs: List[T], sep: String, print: T => this.type): this.type = {
      @tailrec
      def printSeparated(list: List[T]): Unit = list match {
        case Nil =>
        case x :: Nil => print(x)
        case x :: xs =>
          print(x)
          this += sep
          printSeparated(xs)
      }
      printSeparated(xs)
      this
    }

    private def printTrees(trees: List[Tree], sep: String, containingClass: Option[ClassDef] = None)(using elideThis: Option[Symbol]): this.type =
      printList(trees, sep, (t: Tree) => printTree(t, containingClass))

    private def printTypeTrees(trees: List[TypeTree], sep: String)(using elideThis: Option[Symbol] = None): this.type =
      printList(trees, sep, (t: TypeTree) => printTypeTree(t))

    private def printTypes(trees: List[TypeRepr], sep: String)(using elideThis: Option[Symbol]): this.type = {
      @tailrec
      def printSeparated(list: List[TypeRepr]): Unit = list match {
        case Nil =>
        case x :: Nil => printType(x)
        case x :: xs =>
          printType(x)
          this += sep
          printSeparated(xs)
      }
      printSeparated(trees)
      this
    }

    private def printSelectors(selectors: List[Selector]): this.type = {
      @tailrec
      def printSeparated(list: List[Selector]): Unit = list match {
        case Nil =>
        case x :: Nil => printSelector(x)
        case x :: xs =>
          printSelector(x)
          this += ", "
          printSeparated(xs)
      }
      this += "{"
      printSeparated(selectors)
      this += "}"
    }

    private def printCases(cases: List[CaseDef], sep: String): this.type = {
      @tailrec
      def printSeparated(list: List[CaseDef]): Unit = list match {
        case Nil =>
        case x :: Nil => printCaseDef(x)
        case x :: xs =>
          printCaseDef(x)
          this += sep
          printSeparated(xs)
      }
      printSeparated(cases)
      this
    }

    private def printTypeCases(cases: List[TypeCaseDef], sep: String): this.type = {
      @tailrec
      def printSeparated(list: List[TypeCaseDef]): Unit = list match {
        case Nil =>
        case x :: Nil => printTypeCaseDef(x)
        case x :: xs =>
          printTypeCaseDef(x)
          this += sep
          printSeparated(xs)
      }
      printSeparated(cases)
      this
    }

    private def printPatterns(cases: List[Tree], sep: String): this.type = {
      @tailrec
      def printSeparated(list: List[Tree]): Unit = list match {
        case Nil =>
        case x :: Nil => printPattern(x)
        case x :: xs =>
          printPattern(x)
          this += sep
          printSeparated(xs)
      }
      printSeparated(cases)
      this
    }

    private def printTypesOrBounds(types: List[TypeRepr], sep: String)(using elideThis: Option[Symbol]): this.type = {
      @tailrec
      def printSeparated(list: List[TypeRepr]): Unit = list match {
        case Nil =>
        case x :: Nil => printType(x)
        case x :: xs =>
          printType(x)
          this += sep
          printSeparated(xs)
      }
      printSeparated(types)
      this
    }

    private def printTargsDefs(targs: List[(TypeDef, TypeDef)], contextBounds: List[ValDef] = Nil, isDef:Boolean = true)(using elideThis: Option[Symbol]): Unit = {
      if (targs.nonEmpty) {
        @tailrec
        def printSeparated(list: List[(TypeDef, TypeDef)]): Unit = list match {
          case Nil =>
          case x :: Nil => printTargDef(x, contextBounds, isDef = isDef)
          case x :: xs =>
            printTargDef(x, contextBounds, isDef = isDef)
            this += ", "
            printSeparated(xs)
        }

        inSquare(printSeparated(targs))
      }
    }

    private def printTargDef(arg: (TypeDef, TypeDef), contextBounds: List[ValDef] = Nil, isMember: Boolean = false, isDef:Boolean = true)(using elideThis: Option[Symbol]): this.type = {
      val (argDef, argCons) = arg

      if (isDef) {
        if (argDef.symbol.flags.is(Flags.Covariant)) {
          this += highlightDefinition("+")
        } else if (argDef.symbol.flags.is(Flags.Contravariant)) {
          this += highlightDefinition("-")
        }
      }

      def printLambdaParams(lambda: LambdaTypeTree): this.type = {
        def printName(t: TypeDef): Unit = {
          if (t.symbol.flags.is(Flags.Covariant)) {
            this += highlightDefinition("+")
          } else if (t.symbol.flags.is(Flags.Contravariant)) {
            this += highlightDefinition("-")
          }
          this += (t.name match {
            case WildcardName() => "_"
            case s => quoted(s)
          })
        }
        def printParam(t: Tree /*TypeTree | TypeBoundsTree*/): Unit = t match {
          case t: TypeBoundsTree => printBoundsTree(t)
          case t: LambdaTypeTree => printLambdaParams(t)
          case t: TypeTree => printTypeTree(t)
        }
        @tailrec
        def printSeparated(list: List[TypeDef]): Unit = list match {
          case Nil =>
          case x :: Nil =>
            printName(x)
            printParam(x.rhs)
          case x :: xs =>
            printName(x)
            printParam(x.rhs)
            this += ", "
            printSeparated(xs)
        }
        inSquare(printSeparated(lambda.tparams))
        lambda.body match {
          case TypeBoundsTree(lo, hi) =>
            if (lo.tpe.typeSymbol != TypeRepr.of[Nothing].typeSymbol) {
              this += " >: "
              printTypeTree(lo)
            }
            if (hi.tpe.typeSymbol != TypeRepr.of[Any].typeSymbol) {
              this += " <: "
              printTypeTree(hi)
            }
          case _ =>
        }
        this
      }
      this += argCons.name
      argCons.rhs match {
        case rhs: TypeBoundsTree => printBoundsTree(rhs)
        case rhs: WildcardTypeTree =>
          printType(rhs.tpe)
        case rhs @ LambdaTypeTree(tparams, body) =>
          printLambdaParams(rhs)
          if (isMember) {
            body match {
              case TypeBoundsTree(lo, hi) =>
              case MatchTypeTree(Some(bound), _, _) =>
                this +=  " <: "
                printTypeTree(bound)
                this += " = "
                printTypeOrBoundsTree(body)
              case _ =>
                this += " = "
                printTypeOrBoundsTree(body)
            }
          }
          else this
        case rhs: TypeTree =>
          this += " = "
          printTypeTree(rhs)
      }
      contextBounds.foreach {
        case ValDef(_, Applied(tpt, List(targ)), _) if targ.symbol == argCons.symbol =>
          this += ": "
          printTypeTree(tpt)
        case _ =>
      }
      this
    }

    private val WildcardName: Regex = "_\\$\\d+".r

    @tailrec
    private def printSeparatedParamDefs(list: List[ValDef], n: Int, containingClass: Option[ClassDef])(using elideThis: Option[Symbol]): Unit = list match {
      case Nil =>
      case x :: Nil => printParamDef(x, n, containingClass)
      case x :: xs =>
        printParamDef(x, n, containingClass)
        this += ", "
        printSeparatedParamDefs(xs, n + 1, containingClass)
    }

    private def printMethdArgsDefs(args: List[ValDef], n: Int, contextBounds: List[ValDef], containingClass: Option[ClassDef])(using elideThis: Option[Symbol]): Unit = {
      val argFlags = args match {
        case Nil => Flags.EmptyFlags
        case arg :: _ => arg.symbol.flags
      }
      val args2 = args.filterNot(contextBounds.contains)
      if (args.isEmpty || args2.nonEmpty) {
        inParens {
          if (argFlags.is(Flags.Implicit) && !argFlags.is(Flags.Given)) this += "implicit "
          if (argFlags.is(Flags.Given)) this += "using "

          printSeparatedParamDefs(args2, n, containingClass)
        }
      }
    }

    private def printLambdaArgsDefs(args: List[ValDef])(using elideThis: Option[Symbol]): Unit = {
      val argFlags = args match {
        case Nil => Flags.EmptyFlags
        case arg :: _ => arg.symbol.flags
      }
      inParens {
        if (argFlags.is(Flags.Implicit) && !argFlags.is(Flags.Given)) this += "implicit "

        printSeparatedParamDefs(args, 1, containingClass = None)
      }
    }

    private def printAnnotations(trees: List[Term])(using elideThis: Option[Symbol]): this.type = {
      @tailrec
      def printSeparated(list: List[Term]): Unit = list match {
        case Nil =>
        case x :: Nil =>
          printAnnotation(x)
          this += lineBreak()
        case x :: xs =>
          printAnnotation(x)
          this += lineBreak()
          printSeparated(xs)
      }
      printSeparated(trees.reverse)
      this
    }

    private def printParamDef(arg: ValDef, n: Int, containingClass: Option[ClassDef])(using elideThis: Option[Symbol]): Unit = {
      val name = splicedName(arg.symbol).getOrElse(arg.symbol.name)
      val sym = arg.symbol.owner

      arg.symbol.annotations.reverse.foreach { annot => printAnnotation(annot); sb += ' ' }

      if (arg.symbol.flags.is(Flags.Erased)) this += "erased "

      if sym.isDefDef && sym.name == "<init>" then {
        val ClassDef(_, constr, _, _, body) = sym.owner.tree: @unchecked
        if (sym == constr.symbol) {
          body.collectFirst {
            case vdef @ ValDef(`name`, _, _) if vdef.symbol.flags.is(Flags.ParamAccessor) =>
              if (!vdef.symbol.flags.is(Flags.Local)) {
                var printedPrefix = false
                if (vdef.symbol.flags.is(Flags.Override) || vdef.symbol.allOverriddenSymbols.nonEmpty) {
                  this += "override "
                  printedPrefix = true
                }
                printedPrefix  |= printProtectedOrPrivate(vdef)
                if (vdef.symbol.flags.is(Flags.Mutable)) this += highlightDefinition("var ")
                else if (printedPrefix || !vdef.symbol.flags.is(Flags.CaseAccessor)) this += highlightDefinition("val ")
              }
          }
        }
      } // end if

      this += highlightDefinition(quoted(name)) += ": "
      printTypeTree(arg.tpt)

      if (arg.symbol.flags.is(Flags.HasDefault)) {
        containingClass match {
          case Some(classDef) =>
            classDef.body.collectFirst {
              case method@DefDef(name, _, _, Some(body)) if name == sym.name + "$default$" + n =>
                this += " = "
                printTree(body)
            }
          case None =>
        }
      }
    }

    private def printCaseDef(caseDef: CaseDef): this.type = {
      this += highlightDefinition("case ")
      printPattern(caseDef.pattern)
      caseDef.guard match {
        case Some(t) =>
          this += " if "
          printTree(t)
        case None =>
      }
      this += highlightDefinition(" =>")
      indented {
        caseDef.rhs match {
          case Block(Nil, Literal(UnitConstant())) =>
          case Block(stats, expr) =>
            printStats(stats, expr)(using None)
          case body =>
            this += lineBreak()
            printTree(body)
        }
      }
      this
    }

    private def printTypeCaseDef(caseDef: TypeCaseDef): this.type = {
      this += highlightDefinition("case ")
      printTypeTree(caseDef.pattern)
      this += highlightDefinition(" => ")
      printTypeTree(caseDef.rhs)
      this
    }

    @tailrec
    private def printPattern(pattern: Tree): this.type = pattern match {
      case Wildcard() =>
        this += "_"

      case Bind(name, Wildcard()) =>
        this += quoted(name)

      case Bind(name, Typed(Wildcard(), tpt)) =>
        this += highlightDefinition(quoted(name)) += ": "
        printTypeTree(tpt)

      case Bind(name, pattern) =>
        this += quoted(name) += " @ "
        printPattern(pattern)

      case Unapply(fun, implicits, patterns) =>
        val fun2 = fun match {
          case TypeApply(fun2, _) => fun2
          case _ => fun
        }
        fun2 match {
          case Select(extractor, "unapply" | "unapplySeq") =>
            if (!fun.symbol.owner.fullName.startsWith("scala.Tuple")) printTree(extractor)
          case Ident("unapply" | "unapplySeq") =>
            this += fun.symbol.owner.fullName.stripSuffix("$")
          case _ =>
            cannotBeShownAsSource(fun.show(using Printer.TreeStructure))
        }
        inParens(printPatterns(patterns, ", "))

      case Alternatives(trees) =>
        inParens(printPatterns(trees, " | "))

      case TypedOrTest(tree1, tpt) =>
        tree1 match {
          case Wildcard() =>
            this += "_: "
            printTypeTree(tpt)
          case _ =>
            printPattern(tree1)
        }

      case v: Term =>
        printTree(v)

      case _ =>
        cannotBeShownAsSource(pattern.show(using Printer.TreeStructure))

    }

    inline private val qc  = '\''
    inline private val qSc = '"'

    def printConstant(const: Constant): this.type = const match {
      case UnitConstant() => this += highlightLiteral("()")
      case NullConstant() => this += highlightLiteral("null")
      case BooleanConstant(v) => this += highlightLiteral(v.toString)
      case ByteConstant(v) => this += highlightLiteral(v.toString)
      case ShortConstant(v) => this += highlightLiteral(v.toString)
      case IntConstant(v) => this += highlightLiteral(v.toString)
      case LongConstant(v) => this += highlightLiteral(v.toString + "L")
      case FloatConstant(v) => this += highlightLiteral(v.toString + "f")
      case DoubleConstant(v) => this += highlightLiteral(v.toString)
      case CharConstant(v) => this += highlightLiteral(s"$qc${escapedChar(v)}$qc")
      case StringConstant(v) => this += highlightLiteral(s"$qSc${escapedString(v)}$qSc")
      case ClassOfConstant(v) =>
        this += "classOf"
        inSquare(printType(v))
    }

    private def printTypeOrBoundsTree(tpt: Tree)(using elideThis: Option[Symbol] = None): this.type = tpt match {
      case TypeBoundsTree(lo, hi) =>
        this += "? >: "
        printTypeTree(lo)
        this += " <: "
        printTypeTree(hi)
      case tpt: WildcardTypeTree =>
        printType(tpt.tpe)
      case tpt: TypeTree =>
        printTypeTree(tpt)
    }

    /** Print type tree
      *
      *  @param elideThis Shoud printing elide `C.this` for the given class `C`?
      *                   None means no eliding.
      *
      *   Self type annotation and types in parent list should elide current class
      *   prefix `C.this` to avoid type checking errors.
      */
    private def printTypeTree(tree: TypeTree)(using elideThis: Option[Symbol] = None): this.type = tree match {
      case Inferred() =>
        // TODO try to move this logic into `printType`
        def printTypeAndAnnots(tpe: TypeRepr): this.type = tpe match {
          case AnnotatedType(tp, annot) =>
            printTypeAndAnnots(tp)
            this += " "
            printAnnotation(annot)
          case tpe: TypeRef if tpe.typeSymbol == Symbol.requiredClass("java.lang.Object") =>
            this += "scala.AnyRef"
          case tpe: TypeRef if tpe.typeSymbol == Symbol.requiredClass("scala.runtime.Null$") || tpe.typeSymbol == Symbol.requiredClass("scala.runtime.Nothing$") =>
            // scala.runtime.Null$ and scala.runtime.Nothing$ are not modules, those are their actual names
            printType(tpe)
          case tpe: TermRef if tpe.termSymbol.isClassDef && tpe.termSymbol.name.endsWith("$") =>
            printType(tpe)
            this += ".type"
          case tpe: TypeRef if tpe.typeSymbol.isClassDef && tpe.typeSymbol.name.endsWith("$") =>
            printType(tpe)
            this += ".type"
          case tpe @ TermRef(sym, _) =>
            printType(tpe)
            this += ".type"
          case tpe => printType(tpe)
        }
        val tpe = tree.tpe match {
          case tr: TypeRef if tr.qualifier.typeSymbol.companionModule == Symbol.requiredModule("scala") && (tr.name.startsWith("&") || tr.name.startsWith("|")) => tr
          case tpe => tpe.dealiasDeep
        }
        printTypeAndAnnots(tpe)

      case TypeIdent(name) => name match {
        case WildcardName() => this += "*"
        case _ => printType(tree.tpe)
      }

      case TypeSelect(qual, name) =>
        printTree(qual) += "." += highlightType(quoted(name))

      case TypeProjection(qual, name) =>
        printTypeTree(qual) += "#" += highlightType(quoted(name))

      case Singleton(ref) =>
        printTree(ref)
        ref match {
          case Literal(_) => this
          case _ => this += ".type"
        }

      case Refined(tpt, refinements) =>
        if (tpt.symbol == TypeRepr.of[AnyRef].typeSymbol) {
          this += "{ "
        } else {
          printTypeTree(tpt)
          this += " { "
        }
        printTrees(refinements, "; ")
        this += " }"

      case Applied(tpt, args) =>
        tpt.tpe match {
          case tr: TypeRef if  tr.qualifier.typeSymbol.companionModule == Symbol.requiredModule("scala") && tr.name.startsWith("Tuple") =>
            inParens(printTrees(args, ", "))
          case tr: TypeRef if  tr.qualifier.typeSymbol.companionModule == Symbol.requiredModule("scala") && (tr.name.startsWith("Function") || tr.name.startsWith("ContextFunction"))=>
            if (tr.name.endsWith("Function1"))
              printTree(args.head)
            else
              inParens(printTrees(args.init, ", "))
            this += (if (tr.name.startsWith("ContextFunction")) " ?=> " else " => ")
            printTree(args.last)
          case _ =>
            printTypeTree(tpt)
            inSquare(printTrees(args, ", "))
        }

      case Annotated(tpt, annot) =>
        val Annotation(ref, targs, args) = annot: @unchecked
        ref.tpe match {
          case tpe: TypeRef if tpe.typeSymbol == Symbol.requiredClass("scala.annotation.internal.Repeated") =>
            val Types.Sequence(tp) = tpt.tpe: @unchecked
            printType(tp)
            this += highlightType("*")
          case _ =>
            printTypeTree(tpt)
            this += " "
            printAnnotation(annot)
        }

      case MatchTypeTree(bound, selector, cases) =>
        printTypeTree(selector)
        this += highlightKeyword(" match ")
        inBlock(printTypeCases(cases, lineBreak()))

      case ByName(result) =>
        this += highlightType("=> ")
        printTypeTree(result)

      case LambdaTypeTree(tparams, body) =>
        val tparams1 = tparams.filter(tparam => !WildcardName.matches(tparam.name))
        if (tparams1.nonEmpty) {
          printTargsDefs(tparams1.zip(tparams1), isDef = false)
          this += highlightType(" =>> ")
        }
        printTypeOrBoundsTree(body)

      case TypeBind(name, _) =>
        this += highlightType(if (WildcardName.matches(name)) "_" else quoted(name))

      case TypeBlock(_, tpt) =>
        printTypeTree(tpt)

      case _ =>
        cannotBeShownAsSource(tree.show(using Printer.TreeStructure))

    }

    /** Print type
      *
      *  @param elideThis Shoud printing elide `C.this` for the given class `C`?
      *                   None means no eliding.
      *
      *   Self type annotation and types in parent list should elide current class
      *   prefix `C.this` to avoid type checking errors.
      */
    def printType(tpe: TypeRepr)(using elideThis: Option[Symbol] = None): this.type = tpe match {
      case ConstantType(const) =>
        printConstant(const)

      case tpe: TypeRef =>
        val sym = tpe.typeSymbol
        if fullNames then
          tpe.qualifier match {
            case ThisType(tp) if tp.typeSymbol == defn.RootClass || tp.typeSymbol == defn.EmptyPackageClass =>
            case NoPrefix() =>
              if (sym.owner.flags.is(Flags.Package)) {
                // TODO should these be in the prefix? These are at least `scala`, `java` and `scala.collection`.
                val packagePath = sym.owner.fullName.stripPrefix("<root>").stripPrefix("<empty>").stripPrefix(".")
                if (packagePath != "")
                  this += packagePath += "."
              }
            case prefix: TermRef if prefix.termSymbol.isClassDef =>
              printType(prefix)
              this += (if (sym.flags.is(Flags.JavaStatic)) "." else "#")
            case prefix: TypeRef if prefix.typeSymbol.isClassDef =>
              printType(prefix)
              this += (if (sym.flags.is(Flags.JavaStatic)) "." else "#")
            case ThisType(tp) if elideThis.contains(tp.typeSymbol) =>
            case ThisType(TermRef(cdef, _)) if elideThis.nonEmpty && cdef == elideThis.get =>
            case ThisType(TypeRef(cdef, _)) if elideThis.nonEmpty && cdef == elideThis.get =>
            case prefix: TypeRepr =>
              printType(prefix)
              this += "."
          }
        this += highlightType(if (WildcardName.matches(sym.name)) "_" else quoted(sym.name.stripSuffix("$")))

      case TermRef(prefix, name) =>
        if fullNames then
          prefix match {
            case NoPrefix() =>
                this += highlightType(quoted(name))
            case ThisType(tp) if tp.typeSymbol == defn.RootClass || tp.typeSymbol == defn.EmptyPackageClass || elideThis.contains(tp.typeSymbol) =>
                this += highlightType(quoted(name))
            case _ =>
              printType(prefix)
              if (name != "package")
                this += "." += highlightType(quoted(name))
              this
          }
        else
          this += highlightType(quoted(name))

      case tpe @ Refinement(_, _, _) =>
        printRefinement(tpe)

      case AppliedType(tp, args) =>
        tp match {
          case tp: TypeLambda =>
            this += "("
            printType(tp)
            this += ")"
            inSquare(printTypesOrBounds(args, ", "))
          case tp: TypeRef if tp.typeSymbol == Symbol.requiredClass("scala.<repeated>") =>
            this += "_*"
          case _ =>
            if !fullNames && args.lengthCompare(2) == 0 && tp.typeSymbol.flags.is(Flags.Infix) then {
              val lhs = args.head
              val rhs = args(1)
              this += "("
              printType(lhs)
              this += " "
              printType(tp)
              this += " "
              printType(rhs)
              this += ")"
            }
            else
              tp match {
                case tr: TypeRef if tr.qualifier.typeSymbol.companionModule == Symbol.requiredModule("scala") && tr.name.startsWith("Tuple") =>
                  inParens(printTypesOrBounds(args, ", "))
                case tr: TypeRef if tr.qualifier.typeSymbol.companionModule == Symbol.requiredModule("scala") && tr.name.startsWith("Function") =>
                  if (tr.name.endsWith("Function1"))
                    printType(args.head)
                  else
                    inParens(printTypesOrBounds(args.init, ", "))
                  this += " => "
                  printType(args.last)
                case _ =>
                  printType(tp)
                  inSquare(printTypesOrBounds(args, ", "))
              }
        }

      case AndType(left, right) =>
        def componentsOf(tpe: TypeRepr): Seq[TypeRepr] = tpe match { case AndType(l, r) => componentsOf(l) ++ componentsOf(r); case t => Vector(t) }
        this += componentsOf(tpe).map(textOf).sorted.reduceRight("scala.&[" + _ + ", " + _ + "]")

      case AnnotatedType(tp, annot) =>
        val Annotation(ref, targs, args) = annot: @unchecked
        printType(tp)
        this += " "
        printAnnotation(annot)

      case OrType(left, right) =>
        def componentsOf(tpe: TypeRepr): Seq[TypeRepr] = tpe match { case OrType(l, r) => componentsOf(l) ++ componentsOf(r); case t => Vector(t) }
        this += componentsOf(tpe).map(textOf).sorted.reduceRight("scala.|[" + _ + ", " + _ + "]")

      case MatchType(bound, scrutinee, cases) =>
        printType(scrutinee)
        this += highlightKeyword(" match ")
        inBlock(printTypes(cases, lineBreak()))

      case ByNameType(tp) =>
        this += highlightType(" => ")
        printType(tp)

      case ThisType(tp) =>
        tp match {
          case tp: TypeRef if !tp.typeSymbol.flags.is(Flags.Module)=>
            if (tp.name == "$anon") {
              this += highlightType("this")
            } else {
              printFullClassName(tp)
              this += highlightType(".this")
            }
          case TypeRef(prefix, name) if name.endsWith("$") =>
            if (fullNames){
              prefix match {
                case NoPrefix() =>
                case ThisType(tp) if tp.typeSymbol == defn.RootClass || tp.typeSymbol == defn.EmptyPackageClass =>
                case _ =>
                  printType(prefix)
                  this += "."
              }
            }
            this += highlightType(name.stripSuffix("$"))
          case _ =>
            printType(tp)
        }

      case SuperType(thistpe, supertpe) =>
        printType(thistpe)
        this += highlightType(".super")

      case TypeLambda(paramNames, tparams, body) => body match {
        case AppliedType(constructor, arguments) if arguments.map { case ParamRef(_, i) => i; case _ => -1 } == tparams.indices =>
          printType(constructor)
        case _ =>
          inSquare(printMethodicTypeParams(paramNames, tparams))
          this += highlightType(" =>> ")
          printType(body)
      }

      case ParamRef(lambda, idx) =>
        lambda match {
          case MethodType(params, _, _) => this += params(idx)
          case PolyType(params, _, _) => this += params(idx)
          case TypeLambda(params, _, _) => this += params(idx)
        }

      case RecursiveType(tpe) =>
        printType(tpe)

      case RecursiveThis(_) =>
        this += highlightType("this")

      case tpe: MethodType =>
        this += "("
        printList(tpe.paramNames.zip(tpe.paramTypes), ", ",
          (x: (String, TypeRepr)) => (this += quoted(x._1) += ": ").printType(x._2))
        this += ")"
        printType(tpe.resType)

      case tpe: PolyType =>
        this += "["
        printList(tpe.paramNames.zip(tpe.paramBounds), ", ",
          (x: (String, TypeBounds)) => (this += quoted(x._1) += " ").printType(x._2))
        this += "]"
        printType(tpe.resType)

      case tpe@TypeBounds(lo, hi) =>
        this += "?"
        if (lo.typeSymbol != TypeRepr.of[Nothing].typeSymbol) {
          this += " >: "
          printType(lo)
        }
        if (hi.typeSymbol != TypeRepr.of[Any].typeSymbol) {
          this += " <: "
          printType(hi)
        }
        this

      case MatchCase(pat, rhs) =>
        this += "case "
        printType(pat)
        this += " => "
        printType(rhs)

      case FlexibleType(tp) =>
        this += "("
        printType(tp)
        this += ")?"

      case _ =>
        cannotBeShownAsSource(tpe.show(using Printer.TypeReprStructure))
    }

    private def textOf(tpe: TypeRepr)(using elideThis: Option[Symbol] = None): String = {
      val previousLength = sb.length
      printType(tpe)
      val text = sb.substring(previousLength)
      sb.setLength(previousLength)
      text
    }

    private def printSelector(sel: Selector): this.type = sel match {
      case SimpleSelector(name) => this += (if (name == "_") name else quoted(name))
      case OmitSelector(name) => this += quoted(name) += " => _"
      case RenameSelector(name, newName) => this += quoted(name) += " => " += quoted(newName)
      case GivenSelector(bound) =>
        bound match {
          case Some(tpt) =>
            this += "given "
            printTree(tpt)
          case _ =>
            this += "given"
        }
    }

    private def printDefinitionName(tree: Definition): this.type = tree match {
      case ValDef(name, _, _) => this += highlightDefinition(quoted(name))
      case DefDef(name, _, _, _) => this += highlightDefinition(quoted(name))
      case ClassDef(name, _, _, _, _) => this += highlightType(quoted(name.stripSuffix("$")))
      case TypeDef(name, _) => this += highlightType(quoted(name))
    }

    private def printAnnotation(annot: Term)(using elideThis: Option[Symbol]): this.type = {
      val Annotation(ref, targs, args) = annot: @unchecked
      this += "@"
      ref.tpe match {
        case TypeLambda(_, _, AppliedType(tc, _)) => printType(tc)
        case _ => printTypeTree(ref)
      }
      if (targs.nonEmpty)
        inSquare(printTrees(targs, ", "))
      if (args.isEmpty)
        this
      else
        inParens(printTrees(args, ", "))
    }

    private def printDefAnnotations(definition: Definition)(using elideThis: Option[Symbol]): this.type = {
      val annots = definition.symbol.annotations.filter {
        case Annotation(annot, _, _) =>
          val sym = annot.tpe.typeSymbol
          sym != Symbol.requiredClass("scala.forceInline") &&
          sym.maybeOwner != Symbol.requiredClass("scala.annotation.internal")
        case x =>
          cannotBeShownAsSource(x.show(using Printer.TreeStructure))
          false
      }
      printAnnotations(annots)
      this
    }

    private def printRefinement(tpe: TypeRepr)(using elideThis: Option[Symbol]): this.type = {
      @tailrec
      def printMethodicType(tp: TypeRepr): Unit = tp match {
        case tp @ MethodType(paramNames, params, res) =>
          inParens(printMethodicTypeParams(paramNames, params))
          printMethodicType(res)
        case tp @ TypeLambda(paramNames, params, res) =>
          inSquare(printMethodicTypeParams(paramNames, params))
          printMethodicType(res)
        case ByNameType(t) =>
          this += ": "
          printType(t)
        case tp: TypeRepr =>
          this += ": "
          printType(tp)
      }
      def rec(tp: TypeRepr): Unit = tp match {
        case Refinement(parent, name, info) =>
          rec(parent)
          parent match {
            case Refinement(_, _, _) => this += "; "
            case _ =>
          }
          info match {
            case info @ TypeBounds(low, hi) =>
              this += highlightKeyword("type ") += highlightType(name)
              if (low.typeSymbol == hi.typeSymbol) {
                this += " = "
                printType(low)
              } else {
                printBounds(info)
              }
            case ByNameType(_) | MethodType(_, _, _) | TypeLambda(_, _, _) =>
              this += highlightKeyword("def ") += highlightType(name)
              printMethodicType(info)
            case info: TypeRepr =>
              this += highlightKeyword("val ") += highlightDefinition(name)
              printMethodicType(info)
          }
        case tp =>
          if (tpe.typeSymbol == Symbol.requiredClass("java.lang.Object")) {
            this += "{ "
          } else {
            printType(tp)
            this += " { "
          }
      }
      rec(tpe)
      this += " }"
    }

    private def printMethodicTypeParams(paramNames: List[String], params: List[TypeRepr])(using elideThis: Option[Symbol]): Unit = {
      def printInfo(info: TypeRepr) = info match {
        case info: TypeBounds => printBounds(info)
        case info: TypeRepr =>
          this += ": "
          printType(info)
      }
      @tailrec
      def printSeparated(list: List[(String, TypeRepr)]): Unit = list match {
        case Nil =>
        case (name, info) :: Nil =>
          this += quoted(name)
          printInfo(info)
        case (name, info) :: xs =>
          this += quoted(name)
          printInfo(info)
          this += ", "
          printSeparated(xs)
      }
      printSeparated(paramNames.zip(params))
    }

    private def printBoundsTree(bounds: TypeBoundsTree)(using elideThis: Option[Symbol]): this.type = {
      if (bounds.low.tpe.typeSymbol != TypeRepr.of[Nothing].typeSymbol) {
        this += " >: "
        printTypeTree(bounds.low)
      }
      if (bounds.hi.tpe.typeSymbol != TypeRepr.of[Any].typeSymbol) {
        this += " <: "
        printTypeTree(bounds.hi)
      }
      this
    }

    private def printBounds(bounds: TypeBounds)(using elideThis: Option[Symbol]): this.type = {
      if (bounds.low.typeSymbol != TypeRepr.of[Nothing].typeSymbol) {
        this += " >: "
        printType(bounds.low)
      }
      if (bounds.hi.typeSymbol != TypeRepr.of[Any].typeSymbol) {
        this += " <: "
        printType(bounds.hi)
      }
      this
    }

    private def printProtectedOrPrivate(definition: Definition): Boolean = {
      var prefixWasPrinted = false
      def printWithin(within: Option[TypeRepr]) = within match {
        case _ if definition.symbol.flags.is(Flags.Local) => inSquare(this += "this")
        case Some(TypeRef(_, name)) => if (name != definition.symbol.owner.name) inSquare(this += name.stripSuffix("$"))
        case Some(within) => inSquare(printFullClassName(within))
        case _ =>
      }

      if definition.symbol.flags.is(Flags.Protected) then {
        this += highlightKeyword("protected")
        printWithin(definition.symbol.protectedWithin)
        prefixWasPrinted = true
      }
      else {
        val privateWithin = definition.symbol.privateWithin
        if privateWithin.isDefined || definition.symbol.flags.is(Flags.Private) then {
          this += highlightKeyword("private")
          printWithin(definition.symbol.privateWithin)
          prefixWasPrinted = true
        }
      }

      if prefixWasPrinted then
        this += " "
      prefixWasPrinted
    }

    private def printFullClassName(tp: TypeRepr): Unit = {
      def printClassPrefix(prefix: TypeRepr): Unit = prefix match {
        case TypeRef(prefix2, name) if fullNames =>
          printClassPrefix(prefix2)
          this += quoted(name) += "."
        case _ =>
      }
      val TypeRef(prefix, name) = tp: @unchecked
      printClassPrefix(prefix)
      this += name
    }

    private def +=(x: Boolean): this.type = { sb.append(x); this }
    private def +=(x: Byte): this.type = { sb.append(x); this }
    private def +=(x: Short): this.type = { sb.append(x); this }
    private def +=(x: Int): this.type = { sb.append(x); this }
    private def +=(x: Long): this.type = { sb.append(x); this }
    private def +=(x: Float): this.type = { sb.append(x); this }
    private def +=(x: Double): this.type = { sb.append(x); this }
    private def +=(x: Char): this.type = { sb.append(x); this }
    private def +=(x: String): this.type = { sb.append(x); this }

    private def escapedChar(ch: Char): String = (ch: @switch) match {
      case '\b' => "\\b"
      case '\t' => "\\t"
      case '\n' => "\\n"
      case '\f' => "\\f"
      case '\r' => "\\r"
      case '"' => "\\\""
      case '\'' => "\\\'"
      case '\\' => "\\\\"
      case _ => if ch.isControl then f"${"\\"}u${ch.toInt}%04x" else String.valueOf(ch)
    }

    private def escapedString(str: String): String = str flatMap escapedChar

    private def decapitalize(s: String): String =
      if (s.isEmpty) s else s.take(1).toLowerCase + s.drop(1)

    private val names = collection.mutable.Map.empty[Symbol, String]
    private val namesIndex = collection.mutable.Map.empty[String, Int]

    private def splicedName(sym: Symbol): Option[String] = {
      if sym.owner.isClassDef then None
      else names.get(sym).orElse {
        val name0 = sym.name
        val index = namesIndex.getOrElse(name0, 1)
        namesIndex(name0) = index + 1
        val name =
          if index == 1 then name0
          else s"`$name0${index.toString.toCharArray.map {x => (x - '0' + '₀').toChar}.mkString}`"
        names(sym) = name0
        Some(name0)
      }
    }

    private def quoted(name: String): String = {
      val needsQuotes = dotty.tools.dotc.core.StdNames.tpnme.keywords(dotty.tools.dotc.core.Names.typeName(name))
      if (needsQuotes) s"`$name`" else name
    }

    private def cannotBeShownAsSource(x: String): this.type =
      this += s"<$x does not have a source representation>"

    private object SpecialOp {
      def unapply(arg: Tree): Option[(String, List[Term])] = arg match {
        case arg @ Apply(fn, args) =>
          fn.tpe match {
            case tpe @ TermRef(ThisType(TypeRef(_, name)), name2) if name == "<special-ops>" =>
              Some((name2, args))
            case _ => None
          }
        case _ => None
      }
    }

    private object Annotation {
      def unapply(arg: Tree): Option[(TypeTree, List[TypeTree], List[Term])] = arg match {
        case New(annot) => Some((annot, Nil, Nil))
        case Apply(Select(New(annot), "<init>"), args) => Some((annot, Nil, args))
        case Apply(TypeApply(Select(New(annot), "<init>"), targs), args) => Some((annot, targs, args))
        case _ => None
      }
    }

    private object ContextBound {
      def unapply(tree: Tree): Option[ValDef] = tree match {
        case param @ ValDef(name, Applied(_, List(_)), _) if (param.symbol.flags.is(Flags.Implicit) || param.symbol.flags.is(Flags.Given)) && name.startsWith("evidence$") => Some(param)
        case _ => None
      }
    }

    extension (tpe: TypeRepr) {
      private def dealiasDeep: TypeRepr = tpe.dealias match {
        case AppliedType(constructor, arguments) => AppliedType(constructor, arguments.map(_.dealiasDeep))
        case tp => tp
      }
    }

    // TODO Provide some of these in scala.tasty.Reflection.scala and implement them using checks on symbols for performance
    private object Types {

      object Sequence {
        def unapply(tpe: TypeRepr): Option[TypeRepr] = tpe match {
          case AppliedType(seq, (tp: TypeRepr) :: Nil)
              if seq.typeSymbol == Symbol.requiredClass("scala.collection.Seq") || seq.typeSymbol == Symbol.requiredClass("scala.collection.immutable.Seq") =>
            Some(tp)
          case _ => None
        }
      }

      object Repeated {
        def unapply(tpe: TypeRepr): Option[TypeRepr] = tpe match {
          case AppliedType(rep, (tp: TypeRepr) :: Nil) if rep.typeSymbol == Symbol.requiredClass("scala.<repeated>") => Some(tp)
          case _ => None
        }
      }

    }

    private object PackageObject {
      def unapply(tree: Tree): Option[Tree] = tree match {
        case PackageClause(_, ValDef("package", _, _) :: body :: Nil) => Some(body)
        case _ => None
      }
    }
  }
}
