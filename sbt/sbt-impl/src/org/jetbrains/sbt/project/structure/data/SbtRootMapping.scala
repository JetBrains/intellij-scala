package org.jetbrains.sbt.project.structure.data

import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.provider.LocalEelDescriptor
import org.jetbrains.plugins.scala.extensions.PathExt

import java.nio.file.Path
import scala.util.Try

/**
 * Changes the paths that sbt reports so that they start with the path by which the project was opened in the IDE.
 *
 * sbt replaces symbolic links in its base directory with the real directory. So when a project is opened
 * through a link, sbt reports every project path under the real directory. Without the mapping, the modules are
 * on the real path and the project is on the link path and one directory shows as two roots (SCL-26531).
 *
 * Only paths under the project root are mapped. Build URIs are not mapped: sbt knows its builds by these URIs,
 * and the IDE sends them back to sbt in commands.
 *
 * @param roots the real root that sbt reports and the root opened in the IDE, or `None` when they are the same
 */
final class SbtRootMapping private(roots: Option[(real: Path, opened: Path)]) {

  /** Preserves the original string when the path is invalid or needs no mapping. */
  def map(path: String): String =
    if roots.isEmpty then path
    else Try(Path.of(path)).toOption.flatMap(mapToOpenedRoot).fold(path)(_.toString)

  /** Returns the path under the opened root if it starts with the real root. */
  def map(path: Path): Path =
    mapToOpenedRoot(path).getOrElse(path)

  /** The same path under the opened root, or `None` when the path is not under the real root. */
  private def mapToOpenedRoot(path: Path): Option[Path] =
    roots.collect {
      case (real, opened) if path.startsWith(real) => opened.resolve(real.relativize(path))
    }
}

object SbtRootMapping {
  private val Identity: SbtRootMapping = new SbtRootMapping(None)

  /**
   * Creates a mapping when the local project root and its real path differ.
   * Uses [[Identity]] for remote projects and when the file system cannot resolve the root.
   */
  def forRoot(projectRoot: Path, descriptor: EelDescriptor): SbtRootMapping =
    // sbt reports the paths of a remote project in the format of the remote machine, so they cannot be compared
    // with the local root here.
    if descriptor != LocalEelDescriptor.INSTANCE then Identity
    else {
      val openedRoot = projectRoot.toCanonicalPath
      Try(openedRoot.toRealPath()).toOption
        .filter(_ != openedRoot)
        .fold(Identity)(realRoot => new SbtRootMapping(Some((real = realRoot, opened = openedRoot))))
    }
}
