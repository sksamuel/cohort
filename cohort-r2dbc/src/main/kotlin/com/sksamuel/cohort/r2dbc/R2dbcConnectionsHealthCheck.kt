package com.sksamuel.cohort.r2dbc

import com.sksamuel.cohort.HealthCheck
import com.sksamuel.cohort.HealthCheckResult
import io.r2dbc.pool.ConnectionPool

/**
 * A Cohort [HealthCheck] that checks for the number of connections in an R2DBC [ConnectionPool].
 *
 * This is useful to ensure a service has opened a required number of connections before being
 * considered healthy.
 *
 * The check is considered healthy if the allocated connection count - idle and acquired - is >= [minConnections].
 */
class R2dbcConnectionsHealthCheck(
   private val pool: ConnectionPool,
   private val minConnections: Int,
   override val name: String = "r2dbc_open_connections",
) : HealthCheck {

   init {
      // Without this guard, minConnections=0 makes the check vacuously healthy (allocatedSize
      // is always >= 0), so a pool that failed to initialize would still report green.
      require(minConnections > 0) { "minConnections must be > 0, was $minConnections" }
   }

   override suspend fun check(): HealthCheckResult = withMetrics(pool) { metrics ->
      val conns = metrics.allocatedSize()
      val msg = "$conns connection(s) to R2DBC pool $pool [minConnections:$minConnections]"
      if (conns >= minConnections) {
         HealthCheckResult.healthy(msg)
      } else {
         HealthCheckResult.unhealthy(msg, null)
      }
   }
}
