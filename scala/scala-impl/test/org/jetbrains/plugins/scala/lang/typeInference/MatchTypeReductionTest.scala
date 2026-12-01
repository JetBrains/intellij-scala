package org.jetbrains.plugins.scala.lang.typeInference

import com.intellij.openapi.util.registry.Registry
import junit.framework.TestCase.assertEquals
import org.jetbrains.plugins.scala.lang.psi.api.base.types.ScTypeElement
import org.jetbrains.plugins.scala.lang.psi.impl.ScalaPsiElementFactory
import org.jetbrains.plugins.scala.lang.psi.types.{Context, ScMatchType, ScTypeExt, TypePresentationContext}
import org.jetbrains.plugins.scala.lang.typeInference.shims.TupleIntrinsicsTest
import org.jetbrains.plugins.scala.project.ScalaFeatures

class MatchTypeReductionTest extends TupleIntrinsicsTest {
  override protected def setUp(): Unit = {
    super.setUp()
    Registry.get("scala.enable.match.type.intrinsics").setValue(false, getTestRootDisposable)
  }

  override def assertDoesNotReduce(code: String, tpe: String): Unit =
    assertTypeIs(code, tpe, dealias = false)

  override def assertTypeIs(code: String, tpe: String): Unit =
    assertTypeIs(code, tpe, dealias = true)

  private def assertTypeIs(code: String, tpe: String, dealias: Boolean): Unit = {
    val file =
      ScalaPsiElementFactory.createScalaFileFromText(
        transformCode(code),
        ScalaFeatures.onlyByVersion(version)
      )(using getProject)

    val typeElement = file.getLastChild.getLastChild.asInstanceOf[ScTypeElement]

    val actual =
      typeElement
        .`type`()
        .toOption
        .map { tpe =>
          val res =
            if (dealias) tpe.removeAliasDefinitions().updateRecursively {
              case mt: ScMatchType => mt.reduce.getOrElse(mt)
            }
            else tpe

          val text = res.presentableText(using TypePresentationContext(typeElement), Context.Empty)
          text
        }
        .getOrElse("<error>")


    assertEquals(tpe, actual)
  }


  override def testUnion_same(): Unit =
    assertTypeIs(
      "type T = Tuple.Union[(Int, Int)]",
      "Int | (Int | Nothing)"
    )

  override def testUnion_simple(): Unit =
    assertTypeIs(
      "type T = Tuple.Union[(Int, String)]",
      "Int | (String | Nothing)"
    )

  override def testUnion_with_abstract_inner(): Unit =
    assertTypeIs(
      "type T[X] = Tuple.Union[(X, String)]",
      "X | (String | Nothing)"
    )

  override def testSplit_into_rest(): Unit =
    assertDoesNotReduce(
      "type T = Tuple.Drop[(Int, Boolean) ++ (Float *: Tuple), 4]",
      "Tuple.Drop[(Int, Boolean) ++ Float *: Tuple, 4]"
    )

  override def testDrop_into_rest(): Unit =
    assertDoesNotReduce(
      "type T = Tuple.Drop[(Int, Boolean) ++ (Float *: Tuple), 4]",
      "Tuple.Drop[(Int, Boolean) ++ Float *: Tuple, 4]"
    )

  override def testTake_into_rest(): Unit =
    assertDoesNotReduce(
      "type T = Tuple.Take[(Int, Boolean) ++ (Float *: Tuple), 4]",
      "Tuple.Take[(Int, Boolean) ++ Float *: Tuple, 4]"
    )

  override def testElem_elem_is_in_rest(): Unit =
    assertDoesNotReduce(
      "type T = Tuple.Elem[(Int, Boolean) ++ NonEmptyTuple, 2]",
      "Tuple.Elem[(Int, Boolean) ++ NonEmptyTuple, 2]"
    )

  override def testContains_not_before_rest(): Unit =
    assertDoesNotReduce(
      "type T = Tuple.Contains[(Int, Boolean) ++ Tuple, Float]",
      "Tuple.Contains[(Int, Boolean) ++ Tuple, Float]"
    )

  //
  //
  // Disjointness of classes, the expected results are the compiler's (3.7.4)
  //
  //

  private val natCode =
    """sealed trait NatT
      |case class Zero() extends NatT
      |case class Succ[+N <: NatT](n: N) extends NatT
      |
      |type Mod2[N <: NatT] <: NatT = N match
      |  case Zero => Zero
      |  case Succ[Zero] => Succ[Zero]
      |  case Succ[Succ[predPredN]] => Mod2[predPredN]
      |""".stripMargin

  // i15893: two classes that are not traits, neither deriving from the other, are disjoint
  def testDisjointClasses(): Unit = {
    assertTypeIs(s"${natCode}type T = Mod2[Succ[Succ[Succ[Zero]]]]", "Succ[Zero]")
    assertTypeIs(s"${natCode}type T = Mod2[Succ[Succ[Zero]]]", "Zero")
  }

  private val classesAndTraitCode =
    """trait T
      |class C
      |final class F extends C
      |class D extends C
      |
      |type M[X] = X match
      |  case T => Int
      |  case C => String
      |""".stripMargin

  // a final class that doesn't derive from a trait is disjoint from it
  def testFinalClassAndTrait(): Unit =
    assertTypeIs(s"${classesAndTraitCode}type R = M[F]", "String")

  // a class that is not final may have a subclass that derives from a trait
  def testClassAndTrait(): Unit =
    assertTypeIs(s"${classesAndTraitCode}type R = M[D]", "D match { case T => Int; case C => String }")
}
