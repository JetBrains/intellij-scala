package org.jetbrains.plugins.scala.util

import java.nio.file.{Files, Path}
import scala.util.Try

/** Locates Scala plugin checkout directories without the IntelliJ test framework. */
object CheckoutPaths {
  def communityRootFromTestData(testData: Path): Path =
    testData.resolve("../../..").normalize()

  def findExistingChildUpwards(start: Path, child: String): Option[Path] =
    PathOperations.withParents(start.toAbsolutePath.normalize())
      .map(_.resolve(child).normalize())
      .find(Files.exists(_))

  /** Prefer the checkout containing the reference class over the working directory. */
  def communityRoot(referenceClass: Class[?]): Path = {
    val current = Path.of("").toAbsolutePath.normalize()
    val classLocation = Option(referenceClass.getProtectionDomain)
      .flatMap(domain => Option(domain.getCodeSource))
      .flatMap(source => Try(Path.of(source.getLocation.toURI)).toOption)
    findCommunityRoot(classLocation, current)
      .getOrElse(throw new IllegalStateException(s"Cannot find the Community checkout from $current"))
  }

  def findCommunityRoot(classLocation: Option[Path], current: Path): Option[Path] =
    (classLocation.iterator ++ Iterator.single(current)).flatMap(findCommunityRoot).nextOption()

  private def findCommunityRoot(start: Path): Option[Path] =
    PathOperations.withParents(start.toAbsolutePath.normalize())
      .flatMap(path => Iterator(path, path.resolve("community")))
      .find(path => Files.isDirectory(path.resolve("scala/scala-impl/testdata")))
}
