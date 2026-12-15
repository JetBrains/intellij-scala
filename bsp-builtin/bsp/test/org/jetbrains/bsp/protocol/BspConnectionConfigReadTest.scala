package org.jetbrains.bsp.protocol

import com.intellij.openapi.util.io.NioFiles
import com.intellij.testFramework.JavaModuleTestCase
import org.junit.Assert.assertEquals

import java.nio.file.Files

/** [[BspConnectionConfig]] skips connection files that cannot be used to connect. */
class BspConnectionConfigReadTest extends JavaModuleTestCase {

  def testEmptyAndNullConnectionFilesAreSkipped(): Unit = {
    val workspace = Files.createTempDirectory("bsp-read-test")
    try {
      val bspDir = Files.createDirectory(workspace.resolve(".bsp"))
      val valid = Files.writeString(
        bspDir.resolve("valid.json"),
        """{"name": "valid", "version": "1.0", "bspVersion": "2.1.0", "languages": ["scala"], "argv": ["server"]}"""
      )
      Files.writeString(bspDir.resolve("empty.json"), "")
      Files.writeString(bspDir.resolve("null.json"), "null")

      assertEquals(List(valid), BspConnectionConfig.workspaceBspConfigs(workspace).map(_._1))
    } finally NioFiles.deleteRecursively(workspace)
  }
}
