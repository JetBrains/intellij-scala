package org.jetbrains.plugins.scala.lang.typeInference

import org.jetbrains.plugins.scala.{LatestScalaVersions, ScalaVersion}

class Sc3TypedPatternTypeInferenceTest extends TypeInferenceTestBase {
  override protected def supportedIn(version: ScalaVersion): Boolean =
    version >= LatestScalaVersions.Scala_3_0

  def testExplicitExtractorTypeArgument(): Unit = {
    doTest(
      s"""class A
         |case class Id[T](value: String) extends AnyVal
         |object Id {
         |  def unapply[T](str: String): Option[Id[T]] = ???
         |}
         |def byId(id: Id[A]): Unit = ()
         |def test(str: String): Unit = str match {
         |  case Id[A](id) => byId(${START}id$END)
         |}
         |//Id[A]
         |""".stripMargin
    )
    assertNothing(errorsFromScalaCode(getFile))
  }

  def testExplicitUnapplySeqTypeArguments(): Unit = doTest(
    s"""object extract {
       |  def unapplySeq(s: String): Option[Seq[Boolean]] = ???
       |  def unapplySeq[A, B](s: Any)(using Ordering[B]): Option[Seq[(A, B)]] = ???
       |}
       |def test[a](s: String) = s match {
       |  case extract[a, Int](first, rest*) => ${START}first$END
       |}
       |//(a, Int)
       |""".stripMargin
  )

  def testRecursiveExtractorTypeArgument(): Unit = doTest(
    s"""object Extract {
       |  def unapply[A](s: String): Option[A] = s match {
       |    case Extract[List[A]](items) =>
       |      val result = ${START}items$END
       |      result.headOption
       |    case _ => None
       |  }
       |}
       |//List[A]
       |""".stripMargin
  )

  def testExtractorTypeArgumentWithWiderScrutinee(): Unit = doTest(
    s"""case class Box[A](value: A)
       |def test[T](x: Any) = x match {
       |  case Box[T](value) => ${START}value$END
       |}
       |//T
       |""".stripMargin
  )

  def testSCL19565(): Unit = doTest(
    s"""
       |object A {
       |  case class Test(data: String, id: Int)
       |  val test: Test = ???
       |
       |  test match {
       |    case test1: Test =>
       |    val x = test1
       |    ${START}x$END
       |  }
       |}
       |//A.Test
       |""".stripMargin
  )

  def testNestedTypedPattern(): Unit = doTest(
    s"""
       |object A {
       |  case class Test(data: String, id: Int)
       |  trait Foo
       |  val test: Test = ???
       |  test match {
       |    case (test: Test): Foo =>
       |    val x = test
       |    ${START}x$END
       |  }
       |}
       |//A.Foo & A.Test
       |""".stripMargin
  )

  def testComplexPattern(): Unit = doTest(
    s"""
       |object A {
       |  case class Test(data: String, id: Int)
       |  val test: Test = ???
       |  trait Foo
       |  trait Bar
       |
       |  123 match {
       |    case ((xx @ Test(d, i)): Foo): Bar =>
       |    val x = xx
       |    ${START}x$END
       |  }
       |}
       |//Int & A.Bar & A.Foo & A.Test
       |""".stripMargin
  )
}
