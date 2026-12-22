package org.jetbrains.plugins.scala.annotator

import org.jetbrains.plugins.scala.ScalaVersion
import org.jetbrains.plugins.scala.annotator.Message.Error

/**
 * Variance of type parameters in bounds of abstract types and higher-kinded type parameters (SCL-24071).
 *
 * The expected errors were verified with scalac 2.13.16 and 3.7.1, which agree on all the shared cases.
 */
abstract class TypeBoundsVarianceTestBase extends ScalaHighlightingTestBase {

  private def covariantInContravariant(name: String, tpe: String, in: String): Error =
    Error(in, s"Covariant type $name occurs in contravariant position in type $tpe of value $in")

  private def contravariantInCovariant(name: String, tpe: String, in: String): Error =
    Error(in, s"Contravariant type $name occurs in covariant position in type $tpe of value $in")

  def testOwnTypeParameterInBounds(): Unit = assertErrors(
    """trait Test {
      |  type MyAlias1[V] >: V <: Any
      |  type MyAlias2[+V] >: V <: Any
      |  type MyAlias3[-V] >: V <: Any
      |  type MyAlias4[V] >: Nothing <: V
      |  type MyAlias5[+V] >: Nothing <: V
      |  type MyAlias6[-V] >: Nothing <: V
      |}
      |""".stripMargin,
    contravariantInCovariant("V", "V", "MyAlias3"),
    contravariantInCovariant("V", "V", "MyAlias6"),
  )

  def testOwnTypeParameterNestedInBounds(): Unit = assertErrors(
    """trait Out[+A]
      |trait In[-A]
      |
      |trait Test {
      |  type N1[+V] >: Out[V]
      |  type N2[-V] >: Out[V]
      |  type N3[+V] >: In[V]
      |  type N4[-V] >: In[V]
      |  type N5[+V] <: Out[V]
      |  type N6[-V] <: Out[V]
      |  type N7[+V] <: In[V]
      |  type N8[-V] <: In[V]
      |  type N9[+V] >: In[In[V]] <: In[In[V]]
      |}
      |""".stripMargin,
    contravariantInCovariant("V", "Out[V]", "N2"),
    covariantInContravariant("V", "In[V]", "N3"),
    contravariantInCovariant("V", "Out[V]", "N6"),
    covariantInContravariant("V", "In[V]", "N7"),
  )

  def testOwnTypeParameterInWildcardBounds(): Unit = assertErrors(
    """trait Out[+A]
      |
      |trait Test {
      |  type W1[+V] >: Out[_ <: V]
      |  type W2[-V] >: Out[_ <: V]
      |  type W3[+V] >: Out[_ >: V]
      |  type W4[-V] >: Out[_ >: V]
      |  type W5[+V] <: Out[_ <: V]
      |  type W6[-V] <: Out[_ <: V]
      |}
      |""".stripMargin,
    contravariantInCovariant("V", "Out[_ <: V]", "W2"),
    covariantInContravariant("V", "Out[_ >: V]", "W3"),
    contravariantInCovariant("V", "Out[_ <: V]", "W6"),
  )

  def testOwnTypeParameterInBoundsOfOtherTypeParameters(): Unit = assertNoErrors(
    """trait Test {
      |  type P1[+V, W <: V]
      |  type P2[-V, W <: V]
      |  type P3[+V, W >: V]
      |  type P4[-V, W >: V]
      |
      |  type Q1[+V, F[_ <: V]]
      |  type Q2[-V, F[_ <: V]]
      |  type Q3[+V, F[_ >: V]]
      |  type Q4[-V, F[_ >: V]]
      |
      |  type S1[F[+X, Y <: X]]
      |  type S2[F[-X, Y <: X]]
      |  type S3[F[+X, Y >: X]]
      |  type S4[F[-X, Y >: X]]
      |}
      |""".stripMargin
  )

  def testEnclosingClassTypeParameterInBounds(): Unit = assertErrors(
    """trait Test[+X, -Y] {
      |  type O1[V] >: X
      |  type O2[V] <: X
      |  type O3[V] >: Y
      |  type O4[V] <: Y
      |  type O5[W <: X]
      |  type O6[W >: X]
      |  type O7[W <: Y]
      |  type O8[W >: Y]
      |  type O9 >: X
      |  type O10 <: X
      |  type O11 >: Y
      |  type O12 <: Y
      |  type O13[F[_ <: X]]
      |  type O14[F[_ >: X]]
      |  type O15[F[_ <: Y]]
      |  type O16[F[_ >: Y]]
      |  type O17[+V] >: X
      |  type O18[+V] <: Y
      |}
      |""".stripMargin,
    covariantInContravariant("X", "X", "O1"),
    contravariantInCovariant("Y", "Y", "O4"),
    covariantInContravariant("X", "X", "W"),
    contravariantInCovariant("Y", "Y", "W"),
    covariantInContravariant("X", "X", "O9"),
    contravariantInCovariant("Y", "Y", "O12"),
    covariantInContravariant("X", "X", "_"),
    contravariantInCovariant("Y", "Y", "_"),
    covariantInContravariant("X", "X", "O17"),
    contravariantInCovariant("Y", "Y", "O18"),
  )

  def testOwnTypeParameterInBoundsOfHigherKindedTypeParameter(): Unit = assertErrors(
    """trait Test {
      |  type R1[F[+X] <: X]
      |  type R2[F[-X] <: X]
      |  type R3[F[+X] >: X]
      |  type R4[F[-X] >: X]
      |
      |  trait B1[Z[+P] >: P]
      |  trait B2[Z[-P] >: P]
      |  trait B3[Z[+P] <: P]
      |  trait B4[Z[-P] <: P]
      |  trait B5[Y[Z[+P] <: P]]
      |  trait B6[Y[Z[-P] <: P]]
      |  trait B7[Y[Z[+P] >: P]]
      |  trait B8[Y[Z[-P] >: P]]
      |
      |  def m1[F[+X] >: X] = 1
      |  def m2[F[-X] >: X] = 1
      |  def m3[F[+X] <: X] = 1
      |  def m4[F[-X] <: X] = 1
      |}
      |""".stripMargin,
    contravariantInCovariant("X", "X", "F"),
    contravariantInCovariant("X", "X", "F"),
    contravariantInCovariant("P", "P", "Z"),
    contravariantInCovariant("P", "P", "Z"),
    contravariantInCovariant("P", "P", "Z"),
    contravariantInCovariant("P", "P", "Z"),
    contravariantInCovariant("X", "X", "F"),
    contravariantInCovariant("X", "X", "F"),
  )
}

class TypeBoundsVarianceTest_Scala2 extends TypeBoundsVarianceTestBase {
  override protected def supportedIn(version: ScalaVersion): Boolean = version == ScalaVersion.Latest.Scala_2_13
}

class TypeBoundsVarianceTest_Scala3 extends TypeBoundsVarianceTestBase {
  override protected def supportedIn(version: ScalaVersion): Boolean = version == ScalaVersion.Latest.Scala_3

  def testUnionTypeInLowerBound(): Unit = assertNoErrors(
    """trait MyOutput[+A]
      |
      |type MyInput11[+A] >: A | MyOutput[A]
      |type MyInput12[+A] >: A
      |type MyInput13[+A] >: MyOutput[A]
      |""".stripMargin
  )

  def testAnonymousContextParameter(): Unit = assertErrors(
    """trait Ctx[A]
      |
      |trait Test[+T, -U] {
      |  def ok1[A](using Ctx[A]): A
      |  def ok2[A](using Ctx[A])(i: Int)(using Ctx[A]): A
      |  def ok3(using U): Unit
      |  def bad(using T): Unit
      |}
      |""".stripMargin,
    Error("T", "Covariant type T occurs in contravariant position in type T of value T"),
  )

  def testOpaqueTypeWithBounds(): Unit = assertErrors(
    """trait MyOutput[+A]
      |
      |opaque type MyInput21[+A] >: A | MyOutput[A] = A | MyOutput[A]
      |opaque type MyInput22[+A] >: A = A
      |opaque type MyInput23[+A] >: MyOutput[A] = MyOutput[A]
      |
      |opaque type MyInput31[-A] >: A = A
      |opaque type MyInput32[-A] <: MyOutput[A] = MyOutput[A]
      |""".stripMargin,
    Error("MyInput31", "Contravariant type A occurs in covariant position in type A of value MyInput31"),
    Error("MyInput32", "Contravariant type A occurs in covariant position in type MyOutput[A] of value MyInput32"),
  )
}
