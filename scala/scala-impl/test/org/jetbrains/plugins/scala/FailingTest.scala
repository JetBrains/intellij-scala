package org.jetbrains.plugins.scala

import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test

class FailingTest {
  @Test
  def succeeding1(): Unit = {}

  @Test
  def failing1(): Unit = {
    fail("Boom 1!")
  }

  @Test
  def succeeding2(): Unit = {}

  @Test
  def failing2(): Unit = {
    fail("Boom 2!")
  }

  @Test
  def failing3(): Unit = {
    fail("Boom 3!")
  }
}

