package org.jetbrains.plugins.scala.util

import org.jetbrains.plugins.scala.util.PathOperations.syntax.*
import org.junit.Assert.{assertEquals, assertTrue}
import org.junit.Test

import java.nio.file.Files

class PathOperationsTest {
  @Test
  def resolvesChildrenAndWalksParents(): Unit = {
    val root = Files.createTempDirectory("path-operations")
    val nested = Files.createDirectory(root.resolve("nested"))
    val file = Files.createFile(nested.resolve("test.txt"))
    try {
      assertEquals(file, nested / "test.txt")
      assertEquals(Seq(nested), root.children())
      assertEquals(Seq(nested, root), file.parents.take(2).toSeq)
      assertEquals(Seq(file, nested, root), PathOperations.withParents(file).take(3).toSeq)
      assertTrue(PathOperations.withChildren(nested)(_.contains(file)))
    } finally {
      Files.delete(file)
      Files.delete(nested)
      Files.delete(root)
    }
  }
}
