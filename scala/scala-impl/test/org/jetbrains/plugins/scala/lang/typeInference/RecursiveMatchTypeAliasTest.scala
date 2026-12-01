package org.jetbrains.plugins.scala
package lang.typeInference

/**
 * An application of a recursive match type alias is not expanded indefinitely when it is dealiased (see
 * [[Scala3MatchTypeAliasReductionTest]]): the expansions nested in a reduction count towards its depth limit.
 */
class RecursiveMatchTypeAliasTest extends TypeInferenceTestBase {
  // dotc 3.3 accepts the alias of i15158; later versions report a cyclic reference
  override protected def defaultVersionOverride: Option[ScalaVersion] = Some(LatestScalaVersions.Scala_3_3)

  // i15158 (a dotty pos test)
  def testRecursiveAlias(): Unit = checkTextHasNoErrors(
    """class Opt[T]
      |class Buf[A](elts: Any, sz: Int):
      |  def this(n: Int) = this(???, n)
      |object Buf:
      |  def apply[A](elts: Any, sz: Int): Buf[A] = new Buf[A](elts, sz)
      |  def apply[A](n: Int): Buf[A] = apply[A](???, n)
      |
      |def foo(testFun: Any): Unit = {}
      |
      |val x = foo {
      |  type Rec[A] = A match
      |    case String => Opt[Rec[String]]
      |
      |  val arr = new Buf[Rec[String]](8)
      |  val arr2 = Buf[Rec[String]](8)
      |  val arr3 = Buf.apply[Rec[String]](8)
      |}
      |""".stripMargin
  )

  // Each expansion has a larger argument. dotc reports that the recursion limit is exceeded; this only checks that
  // highlighting terminates.
  def testGrowingRecursiveAlias(): Unit = {
    configureFromFileText(
      """class Opt[T]
        |class Buf[A](n: Int)
        |
        |def foo(testFun: Any): Unit = {}
        |
        |val y = foo {
        |  type Grow[A] = A match
        |    case Opt[x] => Opt[Grow[Opt[A]]]
        |
        |  val g = new Buf[Grow[Opt[Int]]](8)
        |}
        |""".stripMargin
    )
    myFixture.doHighlighting()
  }
}
