package org.jetbrains.plugins.scala.lang.typeInference.shims

import org.jetbrains.plugins.scala.TypecheckerTests
import org.jetbrains.plugins.scala.annotator.ScalaHighlightingTestLike
import org.jetbrains.plugins.scala.util.runners.{MultipleScalaVersionsJUnit4Runner, RunWithScalaVersions, TestScalaVersion}
import org.junit.Test
import org.junit.experimental.categories.Category
import org.junit.runner.RunWith

/**
 * `IsConst` for types that are not literal types (SCL-26678). The expectations were checked against the compilers.
 *
 * @see [[https://github.com/scala/scala3/pull/26685]]
 */
abstract class CompileTimeOpsIsConstTestBase extends TypeIntrinsicsTestBase with ScalaHighlightingTestLike {
  protected final val Ops =
    """import scala.compiletime.ops.any.IsConst
      |import scala.compiletime.ops.int.+
      |""".stripMargin

  // A match type that is stuck when its scrutinee is not known
  protected final val Pick =
    """type Pick[T] <: Int = T match
      |  case Int => 1
      |  case _   => 2
      |""".stripMargin

  protected final val Len =
    """type Len[T <: Tuple] <: Int = T match
      |  case EmptyTuple => 0
      |  case _ *: t     => 1 + Len[t]
      |""".stripMargin

  protected final val Probe =
    """type Probe[T] = IsConst[T] match
      |  case true  => "const"
      |  case false => "not-const"
      |""".stripMargin

  protected final val Loop =
    """type Loop[X] = X match
      |  case Int => IsConst[Loop[X]]
      |""".stripMargin

  protected final val Declarations =
    """trait AbstractMember { type A <: Int }
      |object Pinned extends AbstractMember { type A = 5 }
      |object Opaques { opaque type Five = 5 }
      |object MyObject
      |""".stripMargin

  protected final val UnknownOperands = Ops + Pick + Len +
    """object Unknown:
      |  def typeParameter[X]: IsConst[X] = false
      |  def operation[X <: Int]: IsConst[1 + X] = false
      |  def parameter(x: Int): IsConst[x.type] = false
      |  def stuck[X]: IsConst[Pick[X]] = false
      |  def stuckRecursive[X <: Tuple]: IsConst[Len[X]] = false
      |  val opaque: IsConst[Opaques.Five] = false
      |  val projection: IsConst[AbstractMember#A] = false
      |  class Class[T]:
      |    val classTypeParameter: IsConst[T] = false
      |  trait Member:
      |    type T <: Int
      |    val abstractMember: IsConst[T] = false
      |  trait Constructor[F[_ <: Int] <: Int]:
      |    def abstractConstructor[X <: Int]: IsConst[F[X]] = false
      |""".stripMargin

  override protected def setUp(): Unit = {
    super.setUp()

    getFixture.addFileToProject("declarations.scala", Declarations)
  }

  @Test
  def testKnownOperands(): Unit = assertNoErrors(Ops + Pick + Len +
    """type AliasTo1 = 1
      |type AliasToString = String
      |type L[A] = List[A]
      |type AliasWithParameter[A] = IsConst[A]
      |
      |object Known:
      |  val literal: IsConst[1] = true
      |  val aliasToLiteral: IsConst[AliasTo1] = true
      |  val aliasToClass: IsConst[AliasToString] = false
      |  val int: IsConst[Int] = false
      |  val list: IsConst[List[Int]] = false
      |  def listOfTypeParameter[X]: IsConst[List[X]] = false
      |  val aliasToList: IsConst[L[Int]] = false
      |  val obj: IsConst[MyObject.type] = false
      |  val member: IsConst[Pinned.A] = true
      |  val reduced: IsConst[Pick[5]] = true
      |  val reducedRecursive: IsConst[Len[(1, 2, 3)]] = true
      |  def reducedByBound[X <: 5]: IsConst[Pick[X]] = true
      |  val operation: IsConst[1 + Int] = false
      |  val operationOnAlias: IsConst[1 + AliasTo1] = true
      |  final val one = 1
      |  val constant: IsConst[one.type] = true
      |  val i = 1
      |  val value: IsConst[i.type] = false
      |  val pinned: AbstractMember { type A = 5 } = ???
      |  val refined: IsConst[pinned.A] = true
      |  val appliedToLiteral: AliasWithParameter[5] = true
      |  val appliedToClass: AliasWithParameter[Int] = false
      |""".stripMargin
  )

  @Test
  def testReducedMatchType(): Unit = {
    assertTypeIs(Ops + Pick + "type T = IsConst[Pick[5]]", "true")
    assertTypeIs(Ops + Len + "type T = IsConst[Len[(1, 2, 3)]]", "true")
    assertTypeIs(Ops + Pick + "type T[X <: 5] = IsConst[Pick[X]]", "true")
    assertTypeIs(Ops + "type Elem[T] = T match { case List[e] => e }; type T = IsConst[Elem[List[Int]]]", "false")
  }

  @Test
  def testEvaluatedOnceOperandIsKnown(): Unit = {
    assertDoesNotConform(Ops + Probe + "type T[X] = Probe[X]", "\"const\"")
    assertDoesNotConform(Ops + Probe + "type T[X] = Probe[X]", "\"not-const\"")
    assertConforms(Ops + Probe + "type T = Probe[5]", "\"const\"")
    assertConforms(Ops + Probe + "type T = Probe[Int]", "\"not-const\"")
    assertConforms(Ops + Probe + Pick + "type T = Probe[Pick[5]]", "\"const\"")
    assertConforms(Ops + Probe + Len + "type T = Probe[Len[(1, 2, 3)]]", "\"const\"")
    assertConforms(Ops + Probe + Pick + "type T[X <: 5] = Probe[Pick[X]]", "\"const\"")
  }
}

/** Since 3.3.10, 3.9.1 and 3.10.0, `IsConst` is not evaluated for any type that may still become a literal type. */
@Category(Array(classOf[TypecheckerTests]))
@RunWith(classOf[MultipleScalaVersionsJUnit4Runner])
@RunWithScalaVersions(Array(
  TestScalaVersion.Scala_3_3_10_RC1,
  TestScalaVersion.Scala_3_9_1_RC1,
  TestScalaVersion.Scala_3_10
))
final class CompileTimeOpsIsConstTest extends CompileTimeOpsIsConstTestBase {
  @Test
  def testUnknownOperands(): Unit = assertErrorsText(UnknownOperands,
    """Error(false,Expression of type Boolean doesn't conform to expected type IsConst[X])
      |Error(false,Expression of type Boolean doesn't conform to expected type IsConst[1 + X])
      |Error(false,Expression of type Boolean doesn't conform to expected type IsConst[x.type])
      |Error(false,Expression of type Boolean doesn't conform to expected type IsConst[Pick[X]])
      |Error(false,Expression of type Boolean doesn't conform to expected type IsConst[Len[X]])
      |Error(false,Expression of type Boolean doesn't conform to expected type IsConst[Opaques.Five])
      |Error(false,Expression of type Boolean doesn't conform to expected type IsConst[AbstractMember#A])
      |Error(false,Expression of type Boolean doesn't conform to expected type IsConst[T])
      |Error(false,Expression of type Boolean doesn't conform to expected type IsConst[T])
      |Error(false,Expression of type Boolean doesn't conform to expected type IsConst[F[X]])
      |""".stripMargin
  )

  @Test
  def testAbstractType(): Unit = {
    assertTypeIs(Ops + "type T = IsConst[AbstractMember#A]", "IsConst[AbstractMember#A]")
    assertTypeIs(Ops + "type T = IsConst[Opaques.Five]", "IsConst[Opaques.Five]")
    assertTypeIs(Ops + "type T[F[_ <: Int] <: Int, X <: Int] = IsConst[F[X]]", "IsConst[F[X]]")
  }

  @Test
  def testStuckMatchType(): Unit = {
    assertTypeIs(Ops + Pick + "type T[X] = IsConst[Pick[X]]", "IsConst[Pick[X]]")
    assertTypeIs(Ops + Len + "type T[X <: Tuple] = IsConst[Len[X]]", "IsConst[Len[X]]")
    assertTypeIs(Ops + Loop + "type T = IsConst[Loop[Int]]", "IsConst[Loop[Int]]")

    assertDoesNotConform(Ops + Probe + Pick + "type T[X] = Probe[Pick[X]]", "\"const\"")
    assertDoesNotConform(Ops + Probe + Pick + "type T[X] = Probe[Pick[X]]", "\"not-const\"")
    assertDoesNotConform(Ops + Probe + Len + "type T[X <: Tuple] = Probe[Len[X]]", "\"const\"")
    assertDoesNotConform(Ops + Probe + Len + "type T[X <: Tuple] = Probe[Len[X]]", "\"not-const\"")
  }
}

/**
 * Before 3.3.10, 3.9.1 and 3.10.0, `IsConst` is only left unevaluated for a type parameter or a parameter of a method,
 * and is `false` for the other types that are not known yet.
 */
@Category(Array(classOf[TypecheckerTests]))
@RunWith(classOf[MultipleScalaVersionsJUnit4Runner])
@RunWithScalaVersions(Array(TestScalaVersion.Scala_3_8))
final class CompileTimeOpsIsConstOlderCompilersTest extends CompileTimeOpsIsConstTestBase {
  @Test
  def testUnknownOperands(): Unit = assertErrorsText(UnknownOperands,
    """Error(false,Expression of type Boolean doesn't conform to expected type IsConst[X])
      |Error(false,Expression of type Boolean doesn't conform to expected type IsConst[1 + X])
      |Error(false,Expression of type Boolean doesn't conform to expected type IsConst[x.type])
      |""".stripMargin
  )

  @Test
  def testAbstractType(): Unit = {
    assertTypeIs(Ops + "type T = IsConst[AbstractMember#A]", "false")
    assertTypeIs(Ops + "type T = IsConst[Opaques.Five]", "false")
    assertTypeIs(Ops + "type T[F[_ <: Int] <: Int, X <: Int] = IsConst[F[X]]", "false")
  }

  @Test
  def testStuckMatchType(): Unit = {
    assertTypeIs(Ops + Pick + "type T[X] = IsConst[Pick[X]]", "false")
    assertTypeIs(Ops + Len + "type T[X <: Tuple] = IsConst[Len[X]]", "false")
    assertTypeIs(Ops + Loop + "type T = IsConst[Loop[Int]]", "false")

    // https://github.com/scala/scala3/issues/26683
    assertConforms(Ops + Probe + Pick + "type T[X] = Probe[Pick[X]]", "\"not-const\"")
    assertConforms(Ops + Probe + Len + "type T[X <: Tuple] = Probe[Len[X]]", "\"not-const\"")
  }
}
