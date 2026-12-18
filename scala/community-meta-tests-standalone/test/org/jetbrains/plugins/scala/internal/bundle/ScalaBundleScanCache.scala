package org.jetbrains.plugins.scala.internal.bundle

import org.jetbrains.plugins.scala.internal.bundle.ScalaBundleNormalizer.{Finding, ModuleInfoLike, Searcher}

import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap

/**
 * Reuses module scans across the parameterized cases of a bundle grouping test suite.
 *
 * Several bundles can use the same source and resource directories. For example,
 * `ScalaBundle.properties` and `ScalaEditorBundle.properties` both scan `scala/scala-impl`.
 * Without reuse, each bundle check searches those directories again for message-key usages.
 * A scan produces [[Finding]]s containing the key and its source or resource file path;
 * the bundle check uses those findings to verify where its entries are used.
 *
 * Results are shared when the source path, resource path, search pattern, and pattern flags
 * match. Concurrent requests for the same scan share a thread-safe cache. Custom [[Searcher]]
 * subclasses bypass the cache because their behavior or state may not be described by the
 * pattern alone. The tests create a new cache for each parameterized suite: it has no file-change
 * invalidation, so it must not be reused across runs after the scanned files change.
 *
 * Normal bundle checks create a cache with [[ScalaBundleScanCache.apply]], which uses
 * [[ScalaBundleNormalizer.findKeysInModule]] to search each module's source and resource directories.
 * The `scanModule` parameter exists for tests, which can use
 * [[ScalaBundleScanCache.withScannerForTesting]] to supply a stub without reading files. For example:
 * {{{
 * val scanCount = new java.util.concurrent.atomic.AtomicInteger()
 * val cache = ScalaBundleScanCache.withScannerForTesting { _ =>
 *   scanCount.incrementAndGet()
 *   Nil
 * }
 * }}}
 * A test scanner must return equivalent results for modules with the same cache key and support
 * concurrent calls for different keys.
 *
 * @param scanModule function that scans one module for key usages; customizable for tests only
 * @see [[ScalaBundleScanCacheTest]]
 * @see [[ScalaBundleGroupingTest]]
 */
final class ScalaBundleScanCache private (
  scanModule: ModuleInfoLike => List[Finding]
) {
  private case class ScanKey(srcPath: Path, resourcesPath: Path, pattern: String, flags: Int)

  private val scans = new ConcurrentHashMap[ScanKey, List[Finding]]()

  def findKeysInModule(module: ModuleInfoLike): List[Finding] = {
    val searcher = module.searcher
    // A custom searcher can have behavior or state that is not captured by its pattern.
    if (searcher.getClass != classOf[Searcher]) scanModule(module)
    else {
      val pattern = searcher.pattern
      val key = ScanKey(module.srcPath, module.resourcesPath, pattern.pattern(), pattern.flags())
      scans.computeIfAbsent(key, _ => scanModule(module))
    }
  }
}

object ScalaBundleScanCache {
  def apply(): ScalaBundleScanCache = new ScalaBundleScanCache(ScalaBundleNormalizer.findKeysInModule)

  private[bundle] def withScannerForTesting(scanModule: ModuleInfoLike => List[Finding]): ScalaBundleScanCache =
    new ScalaBundleScanCache(scanModule)
}
