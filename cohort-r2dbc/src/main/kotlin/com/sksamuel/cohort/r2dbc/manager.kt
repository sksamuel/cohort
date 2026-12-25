package com.sksamuel.cohort.r2dbc

import com.sksamuel.cohort.db.DataSourceInfo
import com.sksamuel.cohort.db.DataSourceManager
import com.sksamuel.tabby.results.catching
import io.r2dbc.pool.ConnectionPool

/**
 * A [DataSourceManager] for an R2DBC [ConnectionPool].
 *
 * r2dbc-pool does not expose the pool name or its configuration, so the [name] must be
 * supplied, and configuration values that cannot be read are reported as -1 / null.
 */
class R2dbcPoolDataSourceManager(
   private val pool: ConnectionPool,
   private val name: String = "r2dbc",
) : DataSourceManager {

   override fun name(): String = name

   // r2dbc-pool has no API to evict idle connections.
   override fun evict(): Result<Boolean> = Result.success(false)

   override fun info(): Result<DataSourceInfo> = catching {
      val metrics = pool.metrics.orElseThrow { IllegalStateException("Metrics are not available for R2DBC pool $name") }
      DataSourceInfo(
         name = name,
         activeConnections = metrics.acquiredSize(),
         idleConnections = metrics.idleSize(),
         totalConnections = metrics.allocatedSize(),
         threadsAwaitingConnection = metrics.pendingAcquireSize(),
         connectionTimeoutMs = -1,
         idleTimeoutMs = -1,
         maxLifetimeMs = -1,
         leakDetectionThreshold = -1,
         maximumPoolSize = metrics.maxAllocatedSize,
         validationTimeoutMs = -1,
         maximumIdle = -1,
         minIdle = -1,
         maxOpenPreparedStatements = -1,
         testOnBorrow = null,
         testOnReturn = null,
         testOnCreate = null,
      )
   }
}
