package com.sksamuel.cohort.os

import com.sksamuel.tabby.results.catching
import java.lang.management.ManagementFactory

fun getOperatingSystem(): Result<OperatingSystem> = catching {
  OperatingSystem(
    ManagementFactory.getOperatingSystemMXBean().arch,
    ManagementFactory.getOperatingSystemMXBean().name,
    ManagementFactory.getOperatingSystemMXBean().version,
  )
}

data class OperatingSystem(
  val arch: String,
  val name: String,
  val version: String,
)
