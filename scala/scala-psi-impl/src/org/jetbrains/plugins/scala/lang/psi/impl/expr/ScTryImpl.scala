package org.jetbrains.plugins.scala.lang.psi.impl.expr

import com.intellij.lang.ASTNode
import com.intellij.psi.tree.IElementType
import org.jetbrains.plugins.scala.lang.lexer.ScalaTokenTypes
import org.jetbrains.plugins.scala.lang.psi.ScalaPsiBundle
import org.jetbrains.plugins.scala.lang.psi.api.ScBegin
import org.jetbrains.plugins.scala.lang.psi.api.expr.*
import org.jetbrains.plugins.scala.lang.psi.api.statements.ScFunction
import org.jetbrains.plugins.scala.lang.psi.api.statements.ScFunction.CommonNames
import org.jetbrains.plugins.scala.lang.psi.types.api.Nothing
import org.jetbrains.plugins.scala.lang.psi.types.api.designator.ScDesignatorType
import org.jetbrains.plugins.scala.lang.psi.types.result.*
import org.jetbrains.plugins.scala.lang.psi.types.{Compatibility, Context, OpenTypeVariables, ScType, ScTypeExt}
import org.jetbrains.plugins.scala.lang.resolve.ScalaResolveResult
import org.jetbrains.plugins.scala.lang.resolve.processor.MethodResolveProcessor
import org.jetbrains.plugins.scala.lang.resolve.processor.MethodResolveProcessor.InvocationClause
import org.jetbrains.plugins.scala.project.ProjectContext

class ScTryImpl(node: ASTNode) extends ScExpressionImplBase(node) with ScTry with ScBegin {

  import ScTryImpl._

  override def expression: Option[ScExpression] = findChild[ScExpression]

  override def catchBlock: Option[ScCatchBlock] = findChild[ScCatchBlock]

  override def finallyBlock: Option[ScFinallyBlock] = findChild[ScFinallyBlock]

  protected override def innerType(expectedType: Option[ScType]): TypeResult =
    // Typed without an expected type in Scala 3, the branches leave the type variables that occur non-variantly
    // in their types open, they are solved when the types are joined, see OpenTypeVariables
    if (OpenTypeVariables.leftOpenBy(expectedType) && this.joinedBranches.isDefined)
      this.typeWithOpenTypeVariables.map(OpenTypeVariables.solve(_)(using Context(this)))
    else expression.map(e => e.`type`(ExpectedTypePropagation.nested(expectedType, e)).flatMap { tryBlockType =>
      catchBlock.toSeq.flatMap(_.clauses) match {
        case clauses if clauses.nonEmpty =>
          // this branch handles common catch clauses like
          // `catch { case _: Throwable => "" }` or
          // `catch case _: Throwable => ""`
          val catchClausesType = clauses.iterator
            .flatMap(_.expr)
            .map(_.`type`(expectedType).getOrNothing)
            .foldLeft[ScType](Nothing)(_.lub(_))
          Right(tryBlockType.lub(catchClausesType))
        case _ =>
          // this handles the general case where the catch expression is of type [E] Throwable => E
          val maybeExpression = catchBlock.flatMap(_.expression)

          // the bodies of the case clauses of a catch block are typed against the expected type of the try expression
          def handlerType(handler: ScExpression): TypeResult = handler match {
            case block: ScBlock if block.isInCatchBlock && block.hasCaseClauses => block.catchBlockType(expectedType)
            case _                                                             => handler.`type`(expectedType = None)
          }

          val candidates = for {
            expr <- maybeExpression.toSeq
            (tp, processor) <- handlerType(expr).toOption.zip(createProcessor(expr)).toSeq
            candidate <- {
              processor.processType(tp, expr)
              processor.candidates
            }
          } yield candidate

          candidates match {
            case Seq(ScalaResolveResult(function: ScFunction, substitutor)) =>
              function.returnType
                .map(substitutor)
                .map(tryBlockType.lub(_)) // TODO Union type in Scala 3, SCL-23806
            case _ =>
              Right(tryBlockType)
          }
      }
    }).getOrElse(Failure(ScalaPsiBundle.message("nothing.to.type")))

  override protected def keywordTokenType: IElementType = ScalaTokenTypes.kTRY

  override def toString: String = "TryStatement"
}

object ScTryImpl {

  private def createProcessor(expression: ScExpression)
                             (implicit projectContext: ProjectContext): Option[MethodResolveProcessor] =
    expression.elementScope.getCachedClass("java.lang.Throwable")
      .map(ScDesignatorType(_))
      .map(Compatibility.Expression(_))
      .map { compatibilityExpression =>
        val clauses = Seq(InvocationClause.argsOnly(Seq(compatibilityExpression)))

        new MethodResolveProcessor(
          expression,
          CommonNames.Apply,
          clauses,
          Seq.empty
        )
      }
}
