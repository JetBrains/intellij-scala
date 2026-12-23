package org.jetbrains.plugins.scala.lang.psi.stubs

import com.intellij.psi.stubs.NamedStub
import org.jetbrains.plugins.scala.lang.psi.ScalaDeprecatedNameAnnotation
import org.jetbrains.plugins.scala.lang.psi.api.statements.params.ScParameter
import org.jetbrains.plugins.scala.lang.psi.stubs.impl.{ScExpressionOwnerStub, ScTypeElementOwnerStub}

trait ScParameterStub extends NamedStub[ScParameter] with ScStubElement[ScParameter]
  with ScTypeElementOwnerStub[ScParameter]
  with ScExpressionOwnerStub[ScParameter]
  with ScImplicitStub[ScParameter] {

  def isStable: Boolean

  def isDefaultParameter: Boolean

  def isRepeated: Boolean

  def isVal: Boolean

  def isVar: Boolean

  def isCallByNameParameter: Boolean

  def isAnonymous: Boolean

  def declaredDeprecatedName: Option[ScalaDeprecatedNameAnnotation.Declaration]
}
