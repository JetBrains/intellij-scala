package org.jetbrains.plugins.scala.lang.psi.impl.toplevel
package typedef

import com.intellij.lang.ASTNode
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.util.{Key, Pair => JBPair}
import com.intellij.psi._
import com.intellij.psi.impl.source.codeStyle.CodeEditUtil
import com.intellij.psi.impl.source.tree.LeafPsiElement
import com.intellij.psi.impl.{PsiClassImplUtil, PsiSuperMethodImplUtil}
import com.intellij.psi.scope.PsiScopeProcessor
import com.intellij.psi.scope.processor.MethodsProcessor
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.util.{PsiTreeUtil, PsiUtil}
import org.jetbrains.annotations.Nullable
import org.jetbrains.plugins.scala.caches.{ModTracker, cached, cachedInUserData}
import org.jetbrains.plugins.scala.extensions._
import org.jetbrains.plugins.scala.lang.TokenSets.RBRACE_OR_END_STMT
import org.jetbrains.plugins.scala.lang.lexer.{ScalaTokenType, ScalaTokenTypes}
import org.jetbrains.plugins.scala.lang.parser.ScalaElementType
import org.jetbrains.plugins.scala.lang.psi.ScalaClassLookup
import org.jetbrains.plugins.scala.lang.psi.ScalaPsiUtil
import org.jetbrains.plugins.scala.lang.psi.ScalaPsiUtil.isLineTerminator
import org.jetbrains.plugins.scala.lang.psi.api.base.ScPrimaryConstructor
import org.jetbrains.plugins.scala.lang.psi.api.base.types.{ScSelfTypeElement, ScTypeElementExt}
import org.jetbrains.plugins.scala.lang.psi.api.expr.{ScNewTemplateDefinition, ScSelfInvocation}
import org.jetbrains.plugins.scala.lang.psi.api.statements.{ScFunctionDefinition, ScValue, ScVariable}
import org.jetbrains.plugins.scala.lang.psi.api.toplevel.templates.ScExtendsBlock
import org.jetbrains.plugins.scala.lang.psi.api.toplevel.typedef._
import org.jetbrains.plugins.scala.lang.psi.api.toplevel.{ScTypeParametersOwner, ScTypedDefinition}
import org.jetbrains.plugins.scala.lang.psi.impl.ScalaPsiFactory
import org.jetbrains.plugins.scala.lang.psi.impl.ScalaStubBasedElementImpl
import org.jetbrains.plugins.scala.lang.psi.impl.toplevel.synthetic.ScSyntheticClass
import org.jetbrains.plugins.scala.lang.psi.light.ScFunctionWrapper
import org.jetbrains.plugins.scala.lang.psi.stubs.ScTemplateDefinitionStub
import org.jetbrains.plugins.scala.lang.psi.stubs.elements.ScTemplateDefinitionElementType
import org.jetbrains.plugins.scala.lang.psi.types.api.designator.ScThisType
import org.jetbrains.plugins.scala.lang.psi.types.recursiveUpdate.ScSubstitutor
import org.jetbrains.plugins.scala.lang.psi.types.{PhysicalMethodSignature, ScType, ScTypeExt, ScalaType, SmartSuperTypeUtil, TermSignature, TypeSignature}
import org.jetbrains.plugins.scala.lang.resolve.ScalaResolveState.ResolveStateExt
import org.jetbrains.plugins.scala.lang.resolve.processor.BaseProcessor
import org.jetbrains.plugins.scala.lang.scaladoc.psi.api.ScDocResolvableCodeReference
import org.jetbrains.plugins.scala.project.{ProjectContext, ProjectExt, ScalaFeatures, ScalaFeaturesProvider}

import java.{util => ju}
import scala.annotation.tailrec
import scala.collection.mutable
import scala.jdk.CollectionConverters._

abstract class ScTemplateDefinitionImpl[T <: ScTemplateDefinition] private[impl] (
  stub:      ScTemplateDefinitionStub[T],
  nodeType:  ScTemplateDefinitionElementType,
  node:      ASTNode,
  debugName: String // TODO to be moved to ScalaStubBasedElementImpl eventually
) extends ScalaStubBasedElementImpl(stub, nodeType, node)
    with PsiClassFake
    with ScTopLevelStubBasedElement[T, ScTemplateDefinitionStub[T]]
    with ScTemplateDefinition {

  import PsiTreeUtil.isContextAncestor
  import ScTemplateDefinitionImpl._
  import TypeDefinitionMembers._

  override def originalElement: Option[ScTemplateDefinition] = Option(getUserData(originalElemKey))

  override def setOriginal(actualElement: ScTypeDefinition): this.type = {
    putUserData(originalElemKey, actualElement)
    members.foreach { member =>
      member.syntheticNavigationElement = actualElement
      member.syntheticContainingClass = actualElement
    }
    this
  }

  protected def targetTokenType: ScalaTokenType

  override final def toString: String = debugName + ifReadAllowed(s": $name")("")

  override final def targetToken: LeafPsiElement = findChildByType[LeafPsiElement](targetTokenType)

  override final def allTypeSignatures: Iterator[TypeSignature] =
    getTypes(this).allSignatures

  override final def allVals: Iterator[TermSignature] =
    allSignatures.filter(isValSignature)

  override final def allMethods: Iterator[PhysicalMethodSignature] =
    allSignatures.filterByType[PhysicalMethodSignature]

  override final def allSignatures: Iterator[TermSignature] =
    getSignatures(this).allSignatures

  override def getAllMethods: Array[PsiMethod] = {
    val names = mutable.HashSet.empty[String]
    val result = mutable.ArrayBuffer(getConstructors.toSeq*)

    val signatures: Iterator[TermSignature] = allSignatures

    signatures.foreach { signature =>
      this.processWrappersForSignature(
        signature,
        isStatic = false,
        isInterface = isInterface(signature.namedElement)
      )(result.+=(_), names.+=(_))
    }

    // Add synthetic static forwarder methods from the companion object to companion class/trait
    val companion = ScalaPsiUtil.getCompanionModule(this)
    for {
      companion <- companion.iterator
      if addFromCompanion(companion)

      signature <- companion.allSignatures
    } this.processWrappersForSignature(
      signature,
      isStatic = true,
      isInterface = false
    )(method => if (!names.contains(method.getName)) result += method)

    result.toArray
  }

  override def allFunctionsByName(name: String): Iterator[PsiMethod] = {
    TypeDefinitionMembers.getSignatures(this).forName(name)
      .iterator
      .collect {
        case p: PhysicalMethodSignature => p.method
      }
  }

  override def allTermsByName(name: String): Seq[PsiNamedElement] = {
    TypeDefinitionMembers.getSignatures(this).forName(name)
      .iterator
      .collect {
        case s: TermSignature => s.namedElement
      }
      .toSeq
  }


  protected def isInterface(namedElement: PsiNamedElement): Boolean = namedElement match {
    case definition: ScTypedDefinition => definition.isAbstractMember
    case _ => false
  }

  protected def addFromCompanion(companion: ScTypeDefinition): Boolean = false

  override def extendsBlock: ScExtendsBlock = this.stubOrPsiChild[ScExtendsBlock](ScalaElementType.EXTENDS_BLOCK).orNull

  override final def getAllFields: Array[PsiField] =
    PsiClassImplUtil.getAllFields(this)

  override final def getAllInnerClasses: Array[PsiClass] =
    PsiClassImplUtil.getAllInnerClasses(this)

  override def findFieldByName(name: String, checkBases: Boolean): PsiField =
    PsiClassImplUtil.findFieldByName(this, name, checkBases)

  override final def findMethodBySignature(patternMethod: PsiMethod, checkBases: Boolean): PsiMethod =
    PsiClassImplUtil.findMethodBySignature(this, patternMethod, checkBases)

  override final def findMethodsBySignature(patternMethod: PsiMethod, checkBases: Boolean): Array[PsiMethod] =
    PsiClassImplUtil.findMethodsBySignature(this, patternMethod, checkBases)

  override final def findMethodsByName(name: String, checkBases: Boolean): Array[PsiMethod] = name match {
    // these methods may be searched from EDT, search them without building a whole type hierarchy
    // ("suite" is `JUnitUtil.SUITE_METHOD_NAME`, inlined: its module intellij.java.execution.impl is absent on the frontend)
    case "main" | "suite" =>

      val inThisClass = allFunctionsByName(name)

      val files = this.allSupers.flatMap {
        _.containingVirtualFile
      }.asJava

      val scope = GlobalSearchScope.filesScope(getProject, files)
      val inBaseClasses = ScalaClassLookup.instance(getProject)
        .methodsByName(name)(using scope)
        .filter { method =>
          isInheritor(method.containingClass, checkDeep = true)
        }

      (inThisClass ++ inBaseClasses).toArray

    case _ =>
      PsiClassImplUtil.findMethodsByName(this, name, checkBases)
  }

  override final def findMethodsAndTheirSubstitutorsByName(name: String, checkBases: Boolean): ju.List[JBPair[PsiMethod, PsiSubstitutor]] = {

    //the reordering is a hack to enable 'go to test location' for junit test methods defined in traits
    PsiClassImplUtil.findMethodsAndTheirSubstitutorsByName(this, name, checkBases)
      .asScala
      .sortBy { myPair =>
        myPair.first match {
          //          case ScFunctionWrapper(_: ScFunctionDeclaration) => 1
          case wrapper@ScFunctionWrapper(delegate: ScFunctionDefinition) => wrapper.containingClass match {
            case myClass: ScTemplateDefinition if myClass.membersWithSynthetic.contains(delegate) => 0
            case _ => 1
          }
          case _ => 1
        }
      }.asJava
  }

  override final def getAllMethodsAndTheirSubstitutors: ju.List[JBPair[PsiMethod, PsiSubstitutor]] =
    PsiClassImplUtil.getAllWithSubstitutorsByMap(this, PsiClassImplUtil.MemberType.METHOD)

  override final def findInnerClassByName(name: String, checkBases: Boolean): PsiClass =
    PsiClassImplUtil.findInnerByName(this, name, checkBases)

  override final def getVisibleSignatures: ju.Collection[HierarchicalMethodSignature] = cachedInUserData("getVisibleSignatures", this, ModTracker.libraryAware(this)) {
    PsiSuperMethodImplUtil.getVisibleSignatures(this)
  }

  override final def isInheritor(baseClass: PsiClass, checkDeep: Boolean): Boolean =
    Path(baseClass) match {
      case Path.JavaObject => true // These doesn't appear in the superTypes at the moment, so special case required.
      case Path(_, _, kind) if kind.isFinal => false
      case _ if DumbService.getInstance(getProject).isDumb => false
      case path => (if (checkDeep) superPathsDeep() else superPaths()).contains(path)
    }

  private val superPaths = cached("superPaths", ModTracker.physicalPsiChange(getProject), () => {
    supers.map(Path.apply).toSet
  })

  private val superPathsDeep = cached("superPathsDeep", ModTracker.physicalPsiChange(getProject), () => {
    val collected = mutable.Set.empty[Path]

    def dfs(clazz: PsiClass): Unit = {
      val path = Path(clazz)

      if (collected.add(path)) {
        clazz match {
          case definition: ScTemplateDefinition =>
            val supersIterator = definition.supers.iterator
            while (supersIterator.hasNext) {
              dfs(supersIterator.next())
            }
          case _ =>
            val supersIterator = clazz.getSuperTypes.iterator
            while (supersIterator.hasNext) {
              supersIterator.next().resolveGenerics.getElement match {
                case null =>
                case next => dfs(next)
              }
            }
        }
      }
    }

    dfs(this)

    collected.remove(Path(this))
    collected.toSet
  })

  override def processDeclarations(processor: PsiScopeProcessor,
                                   oldState: ResolveState,
                                   lastParent: PsiElement,
                                   place: PsiElement): Boolean =
    processDeclarationsImpl(processor, oldState, lastParent, place)

  protected final def processDeclarationsImpl(
    processor:  PsiScopeProcessor,
    oldState:   ResolveState,
    lastParent: PsiElement,
    place:      PsiElement
  ): Boolean = processor match {
    case _: BaseProcessor =>
      extendsBlock.templateBody match {
        case Some(ancestor)
          if isContextAncestor(ancestor, place, false) && lastParent != null =>
          true
        case _ =>
          processDeclarationsForTemplateBody(processor, oldState, lastParent, place)
      }
    case _ =>
      val languageLevel = processor match {
        case methodProcessor: MethodsProcessor => methodProcessor.getLanguageLevel
        case _                                 => PsiUtil.getLanguageLevel(getProject)
      }
      PsiClassImplUtil.processDeclarationsInClass(
        this,
        processor,
        oldState,
        null,
        this.lastChildStub.orNull,
        place,
        languageLevel,
        false
      )
  }

  def processDeclarationsForTemplateBody(processor: PsiScopeProcessor,
                                         oldState: ResolveState,
                                         @Nullable lastParent: PsiElement,
                                         place: PsiElement): Boolean = {
    if (DumbService.getInstance(getProject).isDumb) return true
    //exception cases
    this match {
      case s: ScTypeParametersOwner => s.typeParametersClause match {
        case Some(tpc) if isContextAncestor(tpc, place, false) => return true
        case _ =>
      }
      case _ =>
    }

    //A self constructor invocation is typechecked in the scope in effect at the point of the enclosing
    //class definition, augmented by the type parameters of the class (SLS 5.3.1), so neither the members
    //nor the constructor parameters of the class are in scope in it: `i` of
    //`class A(i: Int) { def this() = this(i) }` does not resolve, and the using clause of
    //`class A(i: Int)(using String) { def this() = this(1) }` is satisfied from outside the class, not
    //by its own using parameter. The type parameters are processed by the subclasses around this
    //method, so returning here leaves them in scope.
    if (isInSelfInvocationOfThisDefinition(place)) return true

    // Process selftype reference
    selfTypeElement match {
      case Some(se) if se.name != "_" => if (!processor.execute(se, oldState))
        return false
      case _ =>
    }

    val fromType =
      if (ScalaPsiUtil.isPlaceTdAncestor(this, place)) ScThisType(this)
      else                                             ScalaType.designator(this)

    val state = oldState.withFromType(fromType)

    this match {
      case constructorOwner: ScConstructorOwner  =>
        constructorOwner.constructor match {
          case Some(constr) if place != null && PsiTreeUtil.isContextAncestor(constr, place, false) =>
          //ignore, should be processed in ScParameters
          case _ =>
            for (p <- constructorOwner.parameters) {
              ProgressManager.checkCanceled()
              if (processor.is[BaseProcessor]) {
                // don't expose class parameters to Java.
                if (!processor.execute(p, state))
                  return false
              }
            }
        }
      case _ =>
    }

    val eb = extendsBlock
    eb.templateParents match {
      case Some(p) if isContextAncestor(p, place, false) =>
        eb.earlyDefinitions match {
          case Some(ed) => for (m <- ed.members) {
            ProgressManager.checkCanceled()
            m match {
              case _var: ScVariable => for (declared <- _var.declaredElements) {
                ProgressManager.checkCanceled()
                if (!processor.execute(declared, state))
                  return false
              }
              case _val: ScValue => for (declared <- _val.declaredElements) {
                ProgressManager.checkCanceled()
                if (!processor.execute(declared, state))
                  return false
              }
            }
          }
          case None =>
        }
        true
      case _ =>
        eb.earlyDefinitions match {
          case Some(ed) if isContextAncestor(ed, place, true) =>
          case _ =>
            extendsBlock match {
              case e: ScExtendsBlock if e != null =>
                val isUnderExtendsBlock =
                  isContextAncestor(e, place, true) || {
                    val enclosingMember = place.parentOfType[ScMember]
                    if (enclosingMember.exists(_.isSynthetic)) isContextAncestor(this, place, true)
                    else                                       false
                  }

                if (isUnderExtendsBlock ||
                  ScalaPsiUtil.isSyntheticContextAncestor(e, place) ||
                  !isContextAncestor(this, place, true) ||
                  //This is a workaround for referencing type definition member from a link in the ScalaDoc of that type definition:
                  ///** [[Example.myMethod]] */class Example { def myMethod: Int = 42 }
                  //The issue is that ScalaDoc element is attached to the definition
                  //so `isContextAncestor(this, place, true)` returns true and magicCondition1 becomes false
                  place.is[ScDocResolvableCodeReference]) {
                  this match {
                    case t: ScTypeDefinition =>
                      selfTypeElement match {
                        case Some(selfTypeElementValue) =>
                          val magicCondition2 =
                            !isContextAncestor(selfTypeElementValue, place, true) &&
                              isContextAncestor(e.templateBody.orNull, place, true) &&
                              !t.isInstanceOf[ScObject]
                          if (magicCondition2) {
                            processor match {
                              case baseProcessor: BaseProcessor =>
                                baseProcessor.processType(ScThisType(t), place, state)
                                return true
                              case _ =>
                            }
                          }
                        case _ =>
                      }
                    case _ =>
                  }

                  if (!processClassDeclarations(this, processor, state, lastParent, place))
                    return false
                }
              case _ =>
            }
        }
        true
    }
  }

  /**
   * Whether `place` is inside the self invocation of a secondary constructor of this very definition,
   * `this(1)` of `def this() = this(1)`. The self invocation of a nested class is none of ours: the
   * scope of our body is in effect at the point that class is defined.
   */
  private def isInSelfInvocationOfThisDefinition(@Nullable place: PsiElement): Boolean =
    place != null && {
      val invocation = PsiTreeUtil.getContextOfType(place, classOf[ScSelfInvocation], false)
      invocation != null &&
        PsiTreeUtil.getContextOfType(invocation, classOf[ScTemplateDefinition], true) == this
    }

  override def selfTypeElement: Option[ScSelfTypeElement] = {
    val qual = qualifiedName
    if (qual != null && (qual == "scala.Predef" || qual == "scala")) return None
    extendsBlock.selfTypeElement
  }

  override def addMember(member: ScMember, anchor: Option[PsiElement]): ScMember = {
    implicit val projectContext: ProjectContext = member.projectContext
    val templateBodyNode = extendsBlock.templateBody.map(_.getNode)
    templateBodyNode match {
      case Some(body) =>
        addMemberToTemplateBody(member, anchor, body)
      case None =>
        addMemberToEmptyTemplateBody(member, projectContext)
    }
  }

  private def addMemberToTemplateBody(member: ScMember, anchor: Option[PsiElement], templateBody: ASTNode): ScMember = {
    val beforeNode = anchor.map(_.getNode)
      .getOrElse(calcAnchorNodeForNewMember(templateBody))


    if (beforeNode == null) {
      templateBody.addChild(ScalaPsiFactory.detached.createNewLineNode(), beforeNode)
    }

    val memberNode = member.getNode
    CodeEditUtil.addChild(templateBody, memberNode, beforeNode)
    // NOTE: beforeNode might be invalidated inside `CodeEditUtil.addChild` after force reformat
    val newAnchorNode = memberNode.getTreeNext

    if (newAnchorNode != null) {
      val newLineNode = ScalaPsiFactory.detached.createNewLineNode()
      val anchorIsLineTerminator = isLineTerminator(newAnchorNode.getPsi)
      if (anchorIsLineTerminator) {
        templateBody.replaceChild(newAnchorNode, newLineNode)
      } else {
        templateBody.addChild(newLineNode, newAnchorNode)
      }
    }

    member
  }

  private def addMemberToEmptyTemplateBody(member: ScMember, projectContext: ProjectContext): ScMember = {
    //when class doesn't yet have body: `class A`
    val extendsBlockNode = extendsBlock.getNode
    val features: ScalaFeatures = ScalaFeaturesProvider.forPsiOrDefault(extendsBlockNode.getPsi)

    if (!projectContext.project.indentationBasedSyntaxEnabled(features)) {
      val whitespace = ScalaPsiFactory.detached.createWhitespace().getNode
      //Add a whitespace before `{` to make it `class B {}` and not `class B{}
      if (extendsBlock.getFirstChild == null) {
        //When extends block is empty (e.g. in `class A`) we need to add a whitespace before it, because extends block must start with `{`
        extendsBlockNode.getTreeParent.addChild(whitespace, extendsBlockNode)
      }
      else {
        extendsBlockNode.addChild(whitespace)
      }
    }

    val isGiven = this.isInstanceOf[ScGivenDefinition]
    if (isGiven) {
      extendsBlock.templateParents match {
        case Some(templateParents) =>
          def endsWithWithKeyword(node: ASTNode): Boolean = {
            @tailrec
            def isWithKeywordIgnoringWhitespacesAndComments(node: ASTNode): Boolean = node match {
              case null => false
              case node if node.isWhitespaceOrComment =>
                isWithKeywordIgnoringWhitespacesAndComments(node.prevNonWhitespaceNode)
              case node => node.getElementType == ScalaTokenTypes.kWITH
            }

            isWithKeywordIgnoringWhitespacesAndComments(node.getLastChildNode)
          }

          val templateParentsNode = templateParents.getNode
          // `given Foo with Bar` needs `with` after `Bar` to compile with the template body
          // but don't add `with` to `given Foo with` - in this case `with` is a child of the extendsBlock node
          val needsWith = !endsWithWithKeyword(templateParentsNode) && !endsWithWithKeyword(extendsBlockNode)
          if (needsWith) {
            templateParentsNode.addChild(ScalaPsiFactory.detached.createWhitespace().getNode)
            templateParentsNode.addChild(ScalaPsiFactory.detached.createWithKeyword().getNode)
          }
        case _ =>
      }

      // given definition does not have a new line inside a template body
      extendsBlockNode.addChild(ScalaPsiFactory.detached.createWhitespace("\n  ").getNode)
    }
    val bodyElement = ScalaPsiFactory.inFileContext(extendsBlockNode.getPsi).createTemplateBodyWithMember(member.getText, isGiven)
    extendsBlockNode.addChild(bodyElement.getNode)
    members.head
  }

  private def calcAnchorNodeForNewMember(templateBody: ASTNode): ASTNode = {
    val lastChild = templateBody.getLastChildNode
    val isTemplateEndElement = lastChild != null && RBRACE_OR_END_STMT.contains(lastChild.getElementType)
    if (isTemplateEndElement)
      lastChild
    else {
      //We can have empty template body, which doesn't yet has closing element.
      //This can happen e.g. when we have indentation-based body with colon `:` and no code in body: `class A: <caret>`
      //In this case we can't return any anchor, so we return null
      null
    }
  }

  override def deleteMember(member: ScMember): Unit = {
    member.getParent.getNode.removeChild(member.getNode)
  }

  /**
   * Returns the direct Java-facing parent types that this template definition extends or implements.
   *
   * This method does not traverse the full type hierarchy.<br>
   * For class-like template definitions, the "extends" list contains written class parents and the "implements"
   * list contains effective direct interface parents from [[ScExtendsBlock#superTypes]], including synthetic parents
   * such as `Product` and `Serializable` on a case class. A Scala trait is a [[PsiClass#isInterface Java interface]],
   * so its direct parents belong to the "extends" list, just as the parents of a Java interface do.
   *
   * A Scala trait may also have a concrete superclass, which has no faithful Java-interface representation. For example:
   *
   * {{{
   * // Java source
   * public abstract class JavaBase {}
   *
   * // Scala source
   * trait T extends JavaBase
   * class C extends T
   *
   * // Source PSI parent-list types
   * T.getExtendsListTypes()    == [JavaBase]
   * C.getImplementsListTypes() == [T]
   *
   * // Compiled class-file PSI
   * interface T {}                         // no JavaBase superclass
   * class C extends JavaBase implements T {}
   * }}}
   *
   * The source [[ScTrait]] PSI deliberately retains `JavaBase` in [[ScExtendsBlock#supers]],
   * [[ScExtendsBlock#superTypes]], [[PsiClass#getSupers()]], [[PsiClass#getSuperTypes()]], and the syntax-backed
   * "extends" list. A compiled class-file PSI is the source of truth for the JVM shape.
   *
   * This intentional source-PSI/JVM-shape mismatch is a known limitation of representing Scala traits through [[PsiClass]]
   * and is tracked by [[https://youtrack.jetbrains.com/issue/SCL-25714 SCL-25714]].
   *
   * Do not drop `T` from `C`'s "implements" list to approximate the JVM superclass `JavaBase`: callers that need the
   * complete Scala hierarchy must use [[ScExtendsBlock#superTypes]] rather than infer it from the Java parent-list roles.
   *
   * This method is used to calculate [[PsiClass#getExtendsListTypes()]] and [[PsiClass#getImplementsListTypes()]].
   *
   * @param forImplementsList if true, return class types for interfaces, otherwise for classes
   */
  protected def getExtendsOrImplementsListTypes(forImplementsList: Boolean): Array[PsiClassType] = {
    val eb = extendsBlock
    if (eb != null)
      getExtendsOrImplementsListTypes(forImplementsList, eb)
    else
      PsiClassType.EMPTY_ARRAY
  }

  private def getExtendsOrImplementsListTypes(forImplementsList: Boolean, eb: ScExtendsBlock) = {
    val scalaTypes: Seq[ScType] =
      if (forImplementsList) {
        // Use effective ScTypes so synthetic case-class interfaces such as Product reach Java hierarchy traversal,
        // while written generic interface parents retain their type arguments and substitutions.
        eb.superTypes
      } else {
        // Use only syntax-backed parents here: superTypes also appends an implicit java.lang.Object when no class
        // parent is written, but the Java PSI extends-list contract must not expose that implicit root.
        eb.templateParents.toSeq.flatMap(_.allTypeElements).map(_.calcType)
      }

    // Convert the selected Scala types without collapsing them to resolved classes, preserving generic arguments.
    val classTypes = toPsiClassTypes(scalaTypes)

    // A Scala parent clause mixes classes and traits, whereas Java PSI exposes them in separate parent lists.
    classTypes.filter(isInRequestedParentList(_, forImplementsList))
  }

  private def isInRequestedParentList(classType: PsiClassType, forImplementsList: Boolean): Boolean = {
    val resolved = classType.resolve()
    resolved match {
      case psiClass: PsiClass =>
        if (isInterface) {
          // A Scala trait is exposed as a Java interface: its direct interface parents are extended, not implemented.
          // Keep an exceptional concrete superclass in the source-backed extends list (see the method ScalaDoc).
          !forImplementsList
        } else {
          psiClass.isInterface == forImplementsList
        }
      case null => false
    }
  }

  protected final def toPsiClassTypes(scalaTypes: Seq[ScType]): Array[PsiClassType] =
    scalaTypes.map(_.toPsiType).filterByType[PsiClassType].toArray

  override def superClass: Option[PsiClass] =
    for {
      firstSuper  <- superTypes.headOption
      cls         <- firstSuper.extractClass
      if !cls.isInterface // filters out scala traits and java interfaces
    } yield cls

  override def injectedParentTraitConstructorCalls: collection.Set[(ScPrimaryConstructor, ScSubstitutor)] = {
    import SmartSuperTypeUtil.TraverseSupers

    val parentClass = superClass
    val injectedConstructors = new ju.LinkedHashSet[(ScPrimaryConstructor, ScSubstitutor)]()

    def isImplementedBySuperClass(target: PsiClass): Boolean =
      parentClass.fold(false)(ScalaPsiUtil.isInheritorDeep(_, target))

    def isDirectParent(target: PsiClass): Boolean =
      this.isInheritor(target, checkDeep = false)

    superTypes.foreach(tpe =>
      SmartSuperTypeUtil.traverseSuperTypes(
        tpe,
        (_, cls, subst) =>
          cls match {
            case _: ScClass                        => TraverseSupers.Skip
            case cls: PsiClass if !cls.isInterface => TraverseSupers.Skip
            case (trt: ScTrait) & ScConstructorOwner.constructor(cons) =>
              val parameters = cons.parameters

              //Collect parent traits' constructors with implicit/using parameters only,
              //they are "inserted" by the compiler at instantiation site.
              //Skip everything that is indirectly implemented by super class.
              if (
                parameters.nonEmpty && parameters.forall(_.isImplicit) &&
                  !isImplementedBySuperClass(trt) && !isDirectParent(trt)
              ) {
                injectedConstructors.add((cons, subst))
              }

              TraverseSupers.ProcessParents
            case _ => TraverseSupers.ProcessParents
          }
      )
    )

    injectedConstructors.asScala
  }
}

object ScTemplateDefinitionImpl {

  private val originalElemKey: Key[ScTemplateDefinition] = Key.create("ScTemplateDefinition.originalElem")

  sealed abstract class Kind(val isFinal: Boolean)

  object Kind {
    object Class extends Kind(false)
    object Trait extends Kind(false)
    object Object extends Kind(true)
    object NewTd extends Kind(true)
    object SyntheticFinal extends Kind(true)
    object NonScala extends Kind(false)
  }

  case class Path(name: String, qualifiedName: Option[String], kind: Kind)

  object Path {

    val JavaObject: Path = Path(
      CommonClassNames.JAVA_LANG_OBJECT_SHORT,
      Some(CommonClassNames.JAVA_LANG_OBJECT),
      Kind.NonScala
    )

    def apply(clazz: PsiClass): Path = {
      import Kind._
      val kind = clazz match {
        case _: ScTrait => Trait
        case _: ScClass => Class
        case _: ScObject => Object
        case _: ScNewTemplateDefinition => NewTd
        case synthetic: ScSyntheticClass =>
          synthetic.className match {
            case "AnyRef" | "AnyVal" => Class
            case _ => SyntheticFinal
          }
        case _ => NonScala
      }

      Path(clazz.name, Option(clazz.qualifiedName), kind)
    }
  }
}
