package org.jetbrains.plugins.scala.lang.psi.impl.statements
package params

import com.intellij.lang.ASTNode
import com.intellij.psi.PsiElement
import com.intellij.psi.impl.PsiImplUtil
import com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.plugins.scala.JavaArrayFactoryUtil
import org.jetbrains.plugins.scala.caches.{BlockModificationTracker, ModTracker, cached, cachedInUserData}
import org.jetbrains.plugins.scala.extensions._
import org.jetbrains.plugins.scala.lang.TokenSets
import org.jetbrains.plugins.scala.lang.lexer.{ScalaTokenType, ScalaTokenTypes}
import org.jetbrains.plugins.scala.lang.parser.ScalaElementType
import org.jetbrains.plugins.scala.lang.psi.ScalaPsiUtil
import org.jetbrains.plugins.scala.lang.psi.api.base.{ScModifierList, ScPrimaryConstructor}
import org.jetbrains.plugins.scala.lang.psi.api.expr.ScFunctionExpr
import org.jetbrains.plugins.scala.lang.psi.api.statements.params._
import org.jetbrains.plugins.scala.lang.psi.api.statements.{ScExtension, ScFunction, ScParameterOwner, ScSignatureClause}
import org.jetbrains.plugins.scala.lang.psi.api.toplevel.typedef.ScGivenDefinition
import org.jetbrains.plugins.scala.lang.psi.impl.ScalaPsiFactory
import org.jetbrains.plugins.scala.lang.psi.impl.ScalaStubBasedElementImpl
import org.jetbrains.plugins.scala.lang.psi.stubs.ScParamClauseStub

class ScParameterClauseImpl private(stub: ScParamClauseStub, node: ASTNode)
  extends ScalaStubBasedElementImpl(stub, ScalaElementType.PARAM_CLAUSE, node) with ScParameterClause {

  def this(node: ASTNode) = this(null, node)

  def this(stub: ScParamClauseStub) = this(stub, null)

  override def toString: String = "ParametersClause"

  override def parameters: Seq[ScParameter] = _parameters()

  private val _parameters = cached("parameters", ModTracker.anyScalaPsiChange, () => {
    getStubOrPsiChildren[ScParameter](TokenSets.PARAMETERS, JavaArrayFactoryUtil.ScParameterFactory).toSeq
  })

  override def effectiveParameters: Seq[ScParameter] =
    cachedInUserData("effectiveParameters", this, BlockModificationTracker(this)) {
      if (isImplicit) {
        val syntheticParameters = syntheticContextBoundsParameters
        syntheticParameters ++ parameters
      } else
        parameters
    }

  /**
   * Builds synthetic parameters for context bounds that should be prepended to this implicit/using clause.
   *
   * We rely on clause-level metadata (`PrependedContextBoundTypeParametersKey`) computed during owner
   * `effectiveSignatureClauses` construction (via `insertSyntheticSignatureClauses`) instead of
   * re-deriving clause placement here.
   *
   * `ensurePrependedContextBoundMetadataInitialized()` ensures that metadata exists even if
   * `effectiveParameters` is queried directly from a clause before owner-level effective clauses are requested.
   */
  private def syntheticContextBoundsParameters: Seq[ScParameter] = {
    ensurePrependedContextBoundMetadataInitialized()
    val prependedTypeParameters = ScParameterOwner.prependedContextBoundTypeParameters(this)
    if (prependedTypeParameters.isEmpty) return Seq.empty

    val isClassParameter = owner.is[ScPrimaryConstructor]

    // evidence is only merged into the last clause, so this clause determines the evidence kind
    val isUsing = ScParameterOwner.isUsingEvidence(
      Option(ScSignatureClause.TermClause(this)), 
      this
    )

    val maybeSyntheticClause = getParent match {
      case clauses: ScParameters =>
        ScalaPsiUtil.syntheticParamClause(
          prependedTypeParameters,
          clauses,
          isClassParameter,
          isUsing
        )
      case _ => None
    }

    val syntheticParameters = maybeSyntheticClause.toSeq.flatMap(_.parameters)

    syntheticParameters.foreach {
      _.context = this
    }

    syntheticParameters
  }

  private def ensurePrependedContextBoundMetadataInitialized(): Unit =
    owner match {
      case withContextBoundsOwner: ScParameterOwner.WithContextBounds =>
        // Populates clause-level context-bound metadata used below.
        withContextBoundsOwner.effectiveParameterClauses
      case _ => ()
    }

  override def hasParenthesis: Boolean =
    getFirstChild.elementType == ScalaTokenTypes.tLPARENTHESIS &&
      getLastChild.elementType == ScalaTokenTypes.tRPARENTHESIS

  override def hasImplicitKeyword: Boolean = _hasImplicitKeyword()

  private val _hasImplicitKeyword = cached("isImplicit", ModTracker.anyScalaPsiChange, () => {
    import ScModifierList._

    def hasImplicitKeyword =
      findChildByType(ScalaTokenTypes.kIMPLICIT) != null ||
        findChild[ScClassParameter]
          .exists(_.getModifierList.isImplicit)

    byStubOrPsi(_.hasImplicitKeyword)(hasImplicitKeyword)
  })

  override def hasUsingKeyword: Boolean = _hasUsingKeyword()

  private val _hasUsingKeyword = cached("isUsing", ModTracker.anyScalaPsiChange, () => {
    def hasUsingKeyword =
      findChildByType(ScalaTokenType.UsingKeyword) != null

    byStubOrPsi(_.hasUsingKeyword)(hasUsingKeyword)
  })

  override def addParameter(param: ScParameter): ScParameterClause = {
    val params = parameters
    val vararg =
      if (params.isEmpty) false
      else params.last.isRepeatedParameter
    val rParen = if (vararg) params.last.getNode else getLastChild.getNode

    val node = getNode

    def comma = ScalaPsiFactory.detached.createComma().getNode

    def space = ScalaPsiFactory.detached.createNewLineNode(" ")

    if (params.nonEmpty && !vararg) {
      node.addChild(comma, rParen)
      node.addChild(space, rParen)
    }
    node.addChild(param.getNode, rParen)
    if (vararg) {
      node.addChild(comma, rParen)
      node.addChild(space, rParen)
    }
    this
  }

  override def deleteChildInternal(child: ASTNode): Unit = {
    val parameters = this.parameters
    val isParameter = parameters.exists(_.getNode == child)
    def childIsLastParameterToBeDeleted = parameters.length == 1 && isParameter
    def isSingleParameterClause =
      !this.getPrevSiblingNotWhitespaceComment.is[ScParameterClause] &&
        !this.getNextSiblingNotWhitespaceComment.is[ScParameterClause]

    if (childIsLastParameterToBeDeleted && !isSingleParameterClause) {
      this.delete()
    } else if (isParameter) {
      if (childIsLastParameterToBeDeleted) {
        val prev = PsiImplUtil.skipWhitespaceAndCommentsBack(child.getTreePrev)
        if (prev.hasElementType(ScalaTokenTypes.kIMPLICIT) || prev.hasElementType(ScalaTokenType.UsingKeyword)) {
          deleteChildInternal(prev)
        }
      }
      ScalaPsiUtil.deleteElementInCommaSeparatedList(this, child)
    } else {
      super.deleteChildInternal(child)
    }
  }

  override def owner: PsiElement =
    PsiTreeUtil.getContextOfType(
      this,
      true,
      classOf[ScFunctionExpr],
      classOf[ScFunction],
      classOf[ScPrimaryConstructor],
      classOf[ScGivenDefinition],
      classOf[ScExtension]
    )
}
