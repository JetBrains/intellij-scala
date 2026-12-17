package org.jetbrains.plugins.scala.util

import java.nio.file.{Files, Path}
import scala.jdk.CollectionConverters._
import scala.util.Using

/** Filesystem operations that do not require the IntelliJ platform. */
object PathOperations {
  def resolve(path: Path, child: String): Path = path.resolve(child)

  /** The iterator is valid only during `f`; the underlying directory stream is closed afterwards. */
  def withChildren[A](path: Path)(f: Iterator[Path] => A): A =
    Using.resource(Files.list(path))(stream => f(stream.iterator().asScala))

  def children(path: Path): Seq[Path] = withChildren(path)(_.toVector)

  def withParents(path: Path): Iterator[Path] =
    Iterator.iterate(path)(_.getParent).takeWhile(_ != null)

  def parents(path: Path): Iterator[Path] = withParents(path).drop(1)

  object syntax {
    extension (path: Path) {
      def /(child: String): Path = resolve(path, child)
      def children(): Seq[Path] = PathOperations.children(path)
      def parents: Iterator[Path] = PathOperations.parents(path)
    }
  }
}
