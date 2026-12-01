package org.jetbrains.plugins.scala
package lang.typeInference

import com.intellij.openapi.util.registry.Registry

/**
 * An application of a match type alias is reduced when it is looked through (dealiased), as dotc normalizes an applied
 * type, also where no intrinsic computes it. With match type intrinsics off, `Tuple.Append`, `Tuple.Map`,
 * `NamedTuple.Names` or `NamedTuple.Map` are reduced through the library's match types. The expected results are the
 * compiler's (3.7.4).
 */
class Scala3MatchTypeAliasReductionTest extends TypeInferenceTestBase {
  override def supportedIn(version: ScalaVersion): Boolean = version >= ScalaVersion.Latest.Scala_3_7

  override protected def setUp(): Unit = {
    super.setUp()
    Registry.get("scala.enable.match.type.intrinsics").setValue(false, getTestRootDisposable)
  }

  def testNamedTupleNames(): Unit = checkTextHasNoErrors(
    """import scala.NamedTuple
      |val a: Tuple1["name"] = (??? : NamedTuple.Names[(name: String)])
      |""".stripMargin
  )

  def testTupleMap(): Unit = checkTextHasNoErrors(
    """val b: Option[String] *: EmptyTuple = (??? : Tuple.Map[Tuple1[String], Option])
      |""".stripMargin
  )

  def testNamedTupleMap(): Unit = checkTextHasNoErrors(
    """import scala.NamedTuple
      |val c: (name: Option[String]) = (??? : NamedTuple.Map[(name: String), Option])
      |""".stripMargin
  )

  def testNamedTupleMapComponent(): Unit = doTest(
    s"""
       |val x: scala.NamedTuple.Map[(name: String), Option] = null
       |${START}x.name$END
       |// Option[String]
       |""".stripMargin
  )

  // the components are added once, for the expansion of the alias
  def testAliasOfNamedTupleMapComponent(): Unit = checkTextHasNoErrors(
    """import scala.NamedTuple
      |type M[A] = NamedTuple.Map[(name: A), Option]
      |val x: M[String] = ???
      |val y: Option[String] = x.name
      |""".stripMargin
  )

  // `Tuple.Append[EmptyTuple, Id.type]` reduces to `Id.type *: EmptyTuple`, which is `Tuple1[Id.type]`
  def testTupleAppend(): Unit = checkTextHasNoErrors(
    """object Id
      |val e: Tuple1[Id.type] = (??? : Tuple.Append[EmptyTuple, Id.type])
      |""".stripMargin
  )

  def testTupleAppendAsInvariantArgument(): Unit = checkTextHasNoErrors(
    """final class Inv[T]
      |object Id
      |val f: Inv[Tuple1[Id.type]] = (??? : Inv[Tuple.Append[EmptyTuple, Id.type]])
      |""".stripMargin
  )

  // Scala3ExtensionsTest.testSCL26118
  def testTupleAppendInExtensionResult(): Unit = checkTextHasNoErrors(
    """
      |object A {
      |  import scala.Conversion.into
      |
      |  final class Route[T]
      |  object Route:
      |    given Conversion[String, Route[EmptyTuple]] = _ => Route()
      |
      |  object Id
      |
      |  extension [T <: Tuple](route: into[Route[T]])
      |    def /?[P](param: P): Route[Tuple.Append[T, P]] = Route()
      |
      |  val query: Route[Tuple1[Id.type]] = "users" /? Id
      |}
      |""".stripMargin
  )
}
