package org.jetbrains.plugins.scala.util

import org.junit.Assert.assertEquals
import org.junit.Test

import java.nio.file.Files
import java.util.Comparator
import scala.jdk.CollectionConverters._
import scala.util.Using

class CheckoutPathsTest {
  @Test
  def findsCheckoutAndTestDataAcrossDirectories(): Unit = {
    val root = Files.createTempDirectory("scala-checkout")
    try {
      val community = root.resolve("community")
      val testData = Files.createDirectories(community.resolve("scala/scala-impl/testdata"))
      val nested = Files.createDirectories(community.resolve("module/subdirectory"))
      val otherCommunity = root.resolve("other/community")
      Files.createDirectories(otherCommunity.resolve("scala/scala-impl/testdata"))

      assertEquals(community, CheckoutPaths.communityRootFromTestData(testData))
      assertEquals(Some(community), CheckoutPaths.findCommunityRoot(None, root))
      assertEquals(Some(community), CheckoutPaths.findCommunityRoot(None, nested))
      assertEquals(Some(community), CheckoutPaths.findCommunityRoot(Some(nested), otherCommunity))
      assertEquals(Some(otherCommunity), CheckoutPaths.findCommunityRoot(None, otherCommunity))
      assertEquals(Some(testData), CheckoutPaths.findExistingChildUpwards(nested, "scala/scala-impl/testdata"))
      assertEquals(None, CheckoutPaths.findExistingChildUpwards(nested, "no-such-child"))
    } finally {
      Using.resource(Files.walk(root)) { paths =>
        paths.sorted(Comparator.reverseOrder()).iterator().asScala.foreach(Files.deleteIfExists)
      }
    }
  }
}
