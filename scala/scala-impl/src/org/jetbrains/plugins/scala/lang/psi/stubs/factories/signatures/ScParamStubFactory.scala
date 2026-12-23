package org.jetbrains.plugins.scala.lang.psi.stubs.factories.signatures

import com.intellij.psi.PsiElement
import com.intellij.psi.stubs.{StubElement, StubInputStream, StubOutputStream}
import com.intellij.util.ArrayUtil.EMPTY_STRING_ARRAY
import org.jetbrains.plugins.scala.lang.psi.ScalaDeprecatedNameAnnotation.{Declaration, Form}
import org.jetbrains.plugins.scala.lang.psi.api.statements.params.{ScClassParameter, ScParameter}
import org.jetbrains.plugins.scala.lang.psi.stubs.elements.signatures.ScParamElementType
import org.jetbrains.plugins.scala.lang.psi.stubs.factories.{ScStubSerializingElementFactory, StubInputStreamExt, StubOutputStreamExt}
import org.jetbrains.plugins.scala.lang.psi.stubs.impl.ScParameterStubImpl
import org.jetbrains.plugins.scala.lang.psi.stubs.{ScImplicitStub, ScParameterStub}

abstract class ScParamStubFactory[P <: ScParameter](elementType: ScParamElementType[P])
  extends ScStubSerializingElementFactory[ScParameterStub, ScParameter](elementType) {

  private final val NoDeprecatedName          = 0
  private final val DeprecatedNameWithoutName = 1
  private final val FirstDeprecatedNameForm   = 2

  override def serialize(stub: ScParameterStub, dataStream: StubOutputStream): Unit = {
    dataStream.writeName(stub.getName)
    dataStream.writeOptionName(stub.typeText)
    dataStream.writeBoolean(stub.isStable)
    dataStream.writeBoolean(stub.isDefaultParameter)
    dataStream.writeBoolean(stub.isRepeated)
    dataStream.writeBoolean(stub.isVal)
    dataStream.writeBoolean(stub.isVar)
    dataStream.writeBoolean(stub.isCallByNameParameter)
    dataStream.writeBoolean(stub.isAnonymous)
    dataStream.writeOptionName(stub.bodyText)
    stub.declaredDeprecatedName match {
      case None                                  =>
        dataStream.writeByte(NoDeprecatedName)
      case Some(Declaration.NoName)              =>
        dataStream.writeByte(DeprecatedNameWithoutName)
      case Some(Declaration.OldName(name, form)) =>
        dataStream.writeByte(FirstDeprecatedNameForm + form.ordinal)
        dataStream.writeName(name)
    }
    dataStream.writeNames(stub.implicitClassNames)
  }

  override def deserialize(dataStream: StubInputStream, parentStub: StubElement[? <: PsiElement]): ScParameterStub =
    new ScParameterStubImpl(parentStub, elementType,
      name = dataStream.readNameString,
      typeText = dataStream.readOptionName,
      isStable = dataStream.readBoolean,
      isDefaultParameter = dataStream.readBoolean,
      isRepeated = dataStream.readBoolean,
      isVal = dataStream.readBoolean,
      isVar = dataStream.readBoolean,
      isCallByNameParameter = dataStream.readBoolean,
      isAnonymous = dataStream.readBoolean,
      bodyText = dataStream.readOptionName,
      declaredDeprecatedName = dataStream.readByte.toInt match {
        case NoDeprecatedName          => None
        case DeprecatedNameWithoutName => Some(Declaration.NoName)
        case form                      =>
          Some(Declaration.OldName(form = Form.fromOrdinal(form - FirstDeprecatedNameForm), name = dataStream.readNameString))
      },
      implicitClassNames = dataStream.readNames,
    )

  override def createStubImpl(parameter: ScParameter, parentStub: StubElement[? <: PsiElement]): ScParameterStub = {
    val typeText = parameter.typeElement.map {
      _.getText
    }
    val (isVal, isVar, implicitClassNames) = parameter match {
      case parameter: ScClassParameter =>
        (parameter.isVal, parameter.isVar, ScImplicitStub.implicitClassNames(parameter, parameter.typeElement))
      case _ => (false, false, EMPTY_STRING_ARRAY)
    }
    val defaultExprText = parameter.getActualDefaultExpression.map {
      _.getText
    }
    val isAnonymous = parameter.nameId == null

    new ScParameterStubImpl(parentStub, elementType,
      name = parameter.name,
      typeText = typeText,
      isStable = parameter.isStable,
      isDefaultParameter = parameter.baseDefaultParam,
      isRepeated = parameter.isRepeatedParameter,
      isVal = isVal,
      isVar = isVar,
      isCallByNameParameter = parameter.isCallByNameParameter,
      bodyText = defaultExprText,
      declaredDeprecatedName = parameter.declaredDeprecatedName,
      implicitClassNames = implicitClassNames,
      isAnonymous = isAnonymous
    )
  }
}
