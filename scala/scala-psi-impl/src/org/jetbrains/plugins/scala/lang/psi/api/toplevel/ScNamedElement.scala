package org.jetbrains.plugins.scala.lang.psi.api.toplevel

import com.intellij.extapi.psi.StubBasedPsiElementBase
import com.intellij.navigation.ItemPresentation
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.util.text.StringUtil
import com.intellij.psi._
import com.intellij.psi.stubs.{NamedStub, StubElement}
import com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.annotations.Nullable
import org.jetbrains.plugins.scala.caches.{ModTracker, cached}
import org.jetbrains.plugins.scala.extensions.ObjectExt
import org.jetbrains.plugins.scala.icons.Icons
import org.jetbrains.plugins.scala.lang.psi.ScalaPsiPresentationUtils.{
  extensionMethodContainerText,
  extensionMethodPresentableText,
  sourceContainerText
}
import org.jetbrains.plugins.scala.lang.psi.ScalaPsiUtil.isNameContext
import org.jetbrains.plugins.scala.lang.psi.api.ScalaPsiElement
import org.jetbrains.plugins.scala.lang.psi.api.base.patterns.ScCaseClause
import org.jetbrains.plugins.scala.lang.psi.api.expr._
import org.jetbrains.plugins.scala.lang.psi.api.statements.ScFunction
import org.jetbrains.plugins.scala.lang.psi.api.statements.params.ScClassParameter
import org.jetbrains.plugins.scala.lang.psi.api.toplevel.ScNamedElement.AnonymousPlaceholder
import org.jetbrains.plugins.scala.lang.psi.api.toplevel.templates.ScTemplateBody
import org.jetbrains.plugins.scala.lang.psi.api.toplevel.typedef._
import org.jetbrains.plugins.scala.lang.psi.impl.ScalaPsiFactory
import org.jetbrains.plugins.scala.lang.psi.impl.toplevel.synthetic.JavaIdentifier
import org.jetbrains.plugins.scala.lang.refactoring.util.ScalaNamesUtil
import org.jetbrains.plugins.scala.settings.ScalaProjectSettings

import javax.swing.Icon
import scala.annotation.tailrec

trait ScNamedElement extends ScalaPsiElement
  with PsiNameIdentifierOwner
  with NavigatablePsiElement
  with PsiNamedElementWithCustomPresentation
{

  @NlsSafe
  def name: String = _name()

  private val _name = cached("name", ModTracker.anyScalaPsiChange, () => {
    this match {
      case st: StubBasedPsiElementBase[_] => st.getGreenStub match {
        case namedStub: NamedStub[_] => namedStub.getName
        case _ => nameInner
      }
      case _ => nameInner
    }
  })

  override def getPresentationName: String = name

  /**
   * NOTE: implementors that can be anonymous and who's `nameId` can be null should explicitly override this method<br>
   * A fails-safe implementation in the base class was added just in case, to avoid unexpected NPE exceptions
   */
  protected def nameInner: String = {
    val nameId = this.nameId
    if (nameId != null) nameId.getText else AnonymousPlaceholder
  }

  def nameContext: PsiElement = _nameContext()

  private val _nameContext = cached("nameContext", ModTracker.anyScalaPsiChange, () => {
    @tailrec
    def byStub(stub: StubElement[?]): PsiElement = {
      if (stub == null) null
      else {
        val psi = stub.getPsi.asInstanceOf[PsiElement]

        if (isNameContext(psi)) psi
        else byStub(stub.getParentStub)
      }
    }

    @tailrec
    def byAST(element: PsiElement): PsiElement =
      if (element == null || isNameContext(element)) element
      else byAST(element.getParent)

    this match {
      case st: StubBasedPsiElementBase[_] =>
        val stub = st.getStub.asInstanceOf[StubElement[?]]

        if (stub != null) byStub(stub)
        else byAST(this)
      case _ => byAST(this)
    }
  })

  override def getTextOffset: Int = {
    val nameId = this.nameId
    val range = if (nameId != null) nameId.getTextRange else getTextRange
    range.getStartOffset
  }

  override def getName: String = ScalaNamesUtil.toJavaName(name)

  /**
   * PsiElement representing a name identifier
   *
   * @note can be `null` in some cases<br>
   *       '''Example 1''' - anonymous context parameter {{{
   *         def foo(using String): Unit = ()
   *       }}}
   *       '''Example 2''' - anonymous given declaration/definition/structural instance {{{
   *         given String
   *         given String = ???
   *         given MyType with MyTrait with {}
   *       }}}
   *       '''Example 3''' - anonymous class (new template definition) {{{
   *         new Object() {
   *         }
   *       }}}
   */
  @Nullable
  def nameId: PsiElement

  override def getNameIdentifier: PsiIdentifier = {
    val id = nameId
    if (id != null) new JavaIdentifier(id) else null
  }

  override def getIdentifyingElement: PsiElement = nameId

  override def setName(name: String): PsiElement = {
    val id = nameId.getNode
    val parent = id.getTreeParent
    val newId = ScalaPsiFactory.detached.createIdentifier(name)
    parent.replaceChild(id, newId)
    this
  }

  override def getPresentation: ItemPresentation = {
    val _nameContext = nameContext
    val extensionFunction = this match {
      case function: ScFunction if function.isExtensionMethod => Some(function)
      case _                                                  => None
    }
    val classContainer: ScTemplateDefinition = if (_nameContext == null) null else {
      val parent = _nameContext.getParent
      if (parent.is[ScTemplateBody, ScEarlyDefinitions] || this.is[ScClassParameter])
        PsiTreeUtil.getParentOfType(this, classOf[ScTemplateDefinition], true)
      else
        null
    }
    val parentMember = Option(PsiTreeUtil.getParentOfType(this, classOf[ScMember], false))
    new ItemPresentation {
      override def getPresentableText: String =
        extensionFunction.map(extensionMethodPresentableText).getOrElse(name)

      override def getLocationString: String =
        extensionFunction.flatMap(extensionMethodContainerText).getOrElse {
          classContainer match {
            case typeDefinition: ScTypeDefinition =>
              sourceContainerText(typeDefinition).fold("")(container => s"($container)")
            case _: ScNewTemplateDefinition => s"($AnonymousPlaceholder)"
            case _ =>
              //Note, the location of the parent member and name context member can be different.
              //When we have a top-level definition, we use the top-level qualifier.
              //When we have some local element, we just show the closest member text.
              val maybeTopLevelQualifier = _nameContext match {
                case member: ScMember => member.topLevelQualifier
                case _ => None
              }
              maybeTopLevelQualifier.getOrElse {
                val parentMemberTextShort = parentMember.map(m => StringUtil.first(m.getText, 30, true))
                parentMemberTextShort.getOrElse("")
              }
          }
        }
      override def getIcon(open: Boolean): Icon = parentMember.map(_.getIcon(0)).orNull
    }
  }

  override def getIcon(flags: Int): Icon =
    nameContext match {
      case null => null
      case _: ScCaseClause => Icons.PATTERN_VAL
      case x => x.getIcon(flags)
    }

  // See: ScReference.isIndirectReferenceTo
  def aliasExport: Option[PsiNamedElement] = None
}

object ScNamedElement {
  val AnonymousPlaceholder = "<anonymous>"

  def adjusted(element: PsiNamedElement): PsiNamedElement =
    if (!ScalaProjectSettings.in(element.getProject).aliasExportsEnabled) element
    else element match {
      case e: ScNamedElement => e.aliasExport.getOrElse(e)
      case e => e
    }
}
