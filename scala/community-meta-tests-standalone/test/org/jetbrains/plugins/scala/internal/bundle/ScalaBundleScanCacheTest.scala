package org.jetbrains.plugins.scala.internal.bundle

import org.jetbrains.plugins.scala.internal.bundle.ScalaBundleNormalizer.{Finding, ModuleInfo, ModuleInfoLike, Searcher}
import org.junit.Assert.{assertEquals, assertTrue}
import org.junit.Test

import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.{Callable, CountDownLatch, Executors, TimeUnit}

class ScalaBundleScanCacheTest {
  @Test
  def concurrentRequestsShareOneScan(): Unit = {
    val count = new AtomicInteger()
    val scanStarted = new CountDownLatch(1)
    val finishScan = new CountDownLatch(1)
    val ready = new CountDownLatch(8)
    val start = new CountDownLatch(1)
    val result = List(Finding("example.scala", "key")("example.scala"))
    val cache = ScalaBundleScanCache.withScannerForTesting(_ => {
      count.incrementAndGet()
      scanStarted.countDown()
      assertTrue(finishScan.await(30, TimeUnit.SECONDS))
      result
    })
    val pool = Executors.newFixedThreadPool(8)
    try {
      val requests = (1 to 8).map { _ =>
        pool.submit(new Callable[List[Finding]] {
          override def call(): List[Finding] = {
            ready.countDown()
            assertTrue(start.await(30, TimeUnit.SECONDS))
            cache.findKeysInModule(ModuleInfo(Path.of("module")))
          }
        })
      }
      assertTrue(ready.await(30, TimeUnit.SECONDS))
      start.countDown()
      assertTrue(scanStarted.await(30, TimeUnit.SECONDS))
      finishScan.countDown()
      requests.foreach(request => assertEquals(result, request.get(30, TimeUnit.SECONDS)))
      assertEquals(1, count.get())
    } finally {
      start.countDown()
      finishScan.countDown()
      pool.shutdownNow()
    }
  }

  @Test
  def cachesAreIndependentAndCustomSearchersAreNotCached(): Unit = {
    val count = new AtomicInteger()
    val scan: ModuleInfoLike => List[Finding] = _ => {
      count.incrementAndGet()
      Nil
    }
    val module = ModuleInfo(Path.of("module"))
    val first = ScalaBundleScanCache.withScannerForTesting(scan)
    first.findKeysInModule(module)
    first.findKeysInModule(module)
    assertEquals(1, count.get())

    first.findKeysInModule(module.copy(rootPath = Path.of("other-module")))
    assertEquals(2, count.get())

    ScalaBundleScanCache.withScannerForTesting(scan).findKeysInModule(module)
    assertEquals(3, count.get())

    val custom = module.copy(searcher = new Searcher {})
    first.findKeysInModule(custom)
    first.findKeysInModule(custom)
    assertEquals(5, count.get())
  }
}
