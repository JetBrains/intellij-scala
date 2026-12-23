package org.jetbrains.plugins.scala.lang.stubs

import com.intellij.psi.impl.source.PsiFileImpl
import com.intellij.psi.stubs.{SerializationManagerEx, Stub}
import org.jetbrains.plugins.scala.lang.psi.ScalaDeprecatedNameAnnotation.{Declaration, Form}
import org.jetbrains.plugins.scala.lang.psi.stubs.ScParameterStub
import org.junit.Assert.assertEquals

import java.io.{ByteArrayInputStream, ByteArrayOutputStream}
import scala.jdk.CollectionConverters._

class ScParameterStubTest extends ScalaStubTestBase {
  private val Parameters =
    """def f(
      |  @deprecatedName("a") literal: Int,
      |  @deprecatedName(Symbol("b")) symbol: Int,
      |  @deprecatedName(Symbol.apply("c")) symbolApply: Int,
      |  @deprecatedName(scala.Symbol("d")) qualifiedSymbol: Int,
      |  @deprecatedName(Symbol("e"), "1.0") symbolAndSince: Int,
      |  @deprecatedName(Symbol("f".trim)) symbolOfNonLiteral: Int,
      |  @deprecatedName(Other("g")) otherApplication: Int,
      |  @deprecatedName(other.Symbol("h")) otherSymbol: Int,
      |  @deprecatedName omitted: Int,
      |  @deprecatedName() emptyArguments: Int,
      |  @deprecatedName(since = "1.0") sinceOnly: Int,
      |  @deprecatedName(name = "i") named: Int,
      |  @deprecatedName(since = "1.0", name = "j") namedAfterSince: Int,
      |  plain: Int
      |): Unit = ()
      |""".stripMargin

  private val DeclaredDeprecatedNames = Seq(
    "literal"            -> Some(Declaration.OldName("a", Form.Literal)),
    "symbol"             -> Some(Declaration.OldName("b", Form.SymbolApplication)),
    "symbolApply"        -> Some(Declaration.OldName("c", Form.SymbolApplication)),
    "qualifiedSymbol"    -> Some(Declaration.OldName("d", Form.QualifiedSymbolApplication)),
    "symbolAndSince"     -> Some(Declaration.OldName("e", Form.SymbolApplication)),
    "symbolOfNonLiteral" -> None,
    "otherApplication"   -> None,
    "otherSymbol"        -> None,
    "omitted"            -> Some(Declaration.NoName),
    "emptyArguments"     -> Some(Declaration.NoName),
    "sinceOnly"          -> Some(Declaration.NoName),
    "named"              -> None,
    "namedAfterSince"    -> None,
    "plain"              -> None,
  )

  def testDeclaredDeprecatedName(): Unit = {
    var actual = Seq.empty[(String, Option[Declaration])]
    doTest[ScParameterStub](Parameters) { stub =>
      actual :+= stub.getName -> stub.declaredDeprecatedName
    }
    assertEquals(DeclaredDeprecatedNames, actual)
  }

  def testDeclaredDeprecatedNameSurvivesSerialization(): Unit = {
    val stubTree = parseScalaFile(Parameters).asInstanceOf[PsiFileImpl].calcStubTree()

    val serialized = new ByteArrayOutputStream
    SerializationManagerEx.getInstanceEx.serialize(stubTree.getRoot, serialized)
    val deserialized = SerializationManagerEx.getInstanceEx.deserialize(new ByteArrayInputStream(serialized.toByteArray))

    def parametersIn(stub: Stub): Seq[ScParameterStub] = stub match {
      case parameter: ScParameterStub => Seq(parameter)
      case _                          => stub.getChildrenStubs.asScala.toSeq.flatMap(parametersIn)
    }
    assertEquals(DeclaredDeprecatedNames, parametersIn(deserialized).map(stub => stub.getName -> stub.declaredDeprecatedName))
  }
}
