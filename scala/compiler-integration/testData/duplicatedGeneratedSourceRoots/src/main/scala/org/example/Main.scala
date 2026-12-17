package org.example

object Main:
  def main(args: Array[String]): Unit =
    println(s"${BuildInfo.name} ${BuildInfo.version}")
