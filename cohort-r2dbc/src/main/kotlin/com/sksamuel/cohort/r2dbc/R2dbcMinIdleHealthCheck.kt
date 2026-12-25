package com.sksamuel.cohort.r2dbc

import com.sksamuel.cohort.HealthCheck
import com.sksamuel.cohort.HealthCheckResult
import io.r2dbc.pool.ConnectionPool

/**
 * A Cohort [HealthCheck] that checks for the number of idle connections in an R2DBC [ConnectionPool].
 *
 * This is useful to detect when connections are being exhausted.
 *
 * The check is considered healthy if the number of idle connections >= [minIdle].
 */
class R2dbcMinIdleHealthCheck(
   private val pool: ConnectionPool,
   private val minIdle: Int,
   override val name: String = "r2dbc_min_idle",
) : HealthCheck {

   override suspend fun check(): HealthCheckResult = withMetrics(pool) { metrics ->
      val idleConnections = metrics.idleSize()
      val msg = "Idle connections $idleConnections [min required is $minIdle]"
      if (idleConnections >= minIdle) {
         HealthCheckResult.healthy(msg)
      } else {
         HealthCheckResult.unhealthy(msg, null)
      }
   }
}
