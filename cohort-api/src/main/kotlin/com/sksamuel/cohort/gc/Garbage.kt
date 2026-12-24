package com.sksamuel.cohort.gc

import com.sksamuel.tabby.results.catching
import java.lang.management.ManagementFactory

fun getGcInfo(): Result<GCInfo> = catching {
  GCInfo(
    ManagementFactory.getGarbageCollectorMXBeans().map {
      GarbageCollector(
        it.name,
        it.collectionTime,
        it.collectionCount,
      )
    })
}

data class GCInfo(
  val collectors: List<GarbageCollector>,
)

data class GarbageCollector(
  val name: String,
  val collectionTime: Long,
  val collectionCount: Long,
)
