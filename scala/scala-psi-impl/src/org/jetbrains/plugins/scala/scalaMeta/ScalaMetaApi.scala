package org.jetbrains.plugins.scala.scalaMeta

import com.intellij.openapi.application.ApplicationManager
import org.jetbrains.plugins.scala.extensions.ToNullSafe
import org.jetbrains.plugins.scala.lang.psi.ScalaPsiBundle
import org.jetbrains.plugins.scala.lang.psi.api.base.{ScInterpolatedStringLiteral, ScReference}
import org.jetbrains.plugins.scala.lang.psi.api.expr.ScReferenceExpression
import org.jetbrains.plugins.scala.lang.psi.api.statements.ScFunction
import org.jetbrains.plugins.scala.lang.psi.impl.base.patterns.ScInterpolationPatternImpl
import org.jetbrains.plugins.scala.lang.psi.types.nonvalue.Parameter
import org.jetbrains.plugins.scala.lang.psi.types.result.{Failure, TypeResult}
import org.jetbrains.plugins.scala.lang.resolve.ScalaResolveResult

trait ScalaMetaApi
  extends QuasiquoteInferUtilApi
  with ScalaMetaParseExceptionApi

object ScalaMetaApi {
  /** Returns the registered [[ScalaMetaApi]], or an API that recognizes no scalameta quasiquote. */
  def instance: ScalaMetaApi = ApplicationManager.getApplication.getService(classOf[ScalaMetaApi])
    .nullSafe.getOrElse(EmptyScalaMetaApi)

  /** Only the scala-meta-impl module registers [[ScalaMetaApi]]; the basic plugin runs without it. */
  private object EmptyScalaMetaApi extends ScalaMetaApi {
    override def isMetaQQ(ref: ScReference): Boolean = false

    override def isMetaQQ(fun: ScFunction): Boolean = false

    override def getMetaQQExpectedTypes(srr: ScalaResolveResult, stringContextApplicationRef: ScReferenceExpression): Seq[Parameter] =
      Seq.empty

    override def getMetaQQExprType(pat: ScInterpolatedStringLiteral): TypeResult =
      Failure(ScalaPsiBundle.message("scala.meta.quasiquotes.are.not.supported"))(using pat.projectContext)

    override def getMetaQQPatternTypes(pat: ScInterpolationPatternImpl): Seq[String] = Seq.empty

    override def extractScalaMetaParseException(throwable: Throwable): Option[(String, Int)] = None
  }
}
