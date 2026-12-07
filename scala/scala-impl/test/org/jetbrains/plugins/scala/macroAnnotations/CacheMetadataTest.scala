package org.jetbrains.plugins.scala.macroAnnotations

import org.jetbrains.plugins.scala.base.ScalaFixtureTestCase
import org.jetbrains.plugins.scala.caches.{ModTracker, cached}
import org.junit.Assert.assertTrue

/** Ensure that id and name are shared between Cache instances
 *
 *  @see [[org.jetbrains.plugins.scala.caches.idFor]]
 *  @see [[org.jetbrains.plugins.scala.caches.nameFor]]
 *
 *  @see https://youtrack.jetbrains.com/issue/SCL-26384#focus=Comments-27-14629331.0-0
 */
class CacheMetadataTest extends ScalaFixtureTestCase {
  def testCache0(): Unit = {
    class Foo {
      val currentTime: () => Long = cached("currentTime", ModTracker.physicalPsiChange(getProject), () => {
        System.currentTimeMillis()
      })
    }

    val foo1 = new Foo()
    val foo2 = new Foo()

    val (id1, name1) = foo1.currentTime.idAndName
    val (id2, name2) = foo2.currentTime.idAndName

    assertTrue("ids must reference the same String instance", id1.eq(id2))
    assertTrue("names must reference the same String instance", name1.eq(name2))
  }

  def testCacheN(): Unit = {
    class Foo {
      val currentTime: Int => Long = cached("currentTime", ModTracker.physicalPsiChange(getProject), offset => {
        System.currentTimeMillis()
      })
    }

    val foo1 = new Foo()
    val foo2 = new Foo()

    val (id1, name1) = foo1.currentTime.idAndName
    val (id2, name2) = foo2.currentTime.idAndName

    assertTrue("ids must reference the same String instance", id1.eq(id2))
    assertTrue("names must reference the same String instance", name1.eq(name2))
  }

  extension (f: AnyRef) {
    // Cache classes are an implementation detail and are private; primary constructor parameters are not vals
    // We cannot access the metadata when Tracer is not enabled and otherwise the metadata differ
    def idAndName: (String, String) = {
      val argValue = read(f, "arg$1")
      val id = read(argValue, "id")
      val name = read(argValue, "name")
      (id.asInstanceOf[String], name.asInstanceOf[String])
    }

    private def read(value: AnyRef, field: String): AnyRef = {
      val valueClass = value.getClass // Cache
      val valueField = valueClass.getDeclaredField(field)
      valueField.setAccessible(true)
      valueField.get(value)
    }
  }
}
