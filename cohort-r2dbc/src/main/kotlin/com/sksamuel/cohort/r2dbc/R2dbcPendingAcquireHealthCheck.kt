package com.sksamuel.cohort.r2dbc

import com.sksamuel.cohort.HealthCheck
import com.sksamuel.cohort.HealthCheckResult
import io.r2dbc.pool.ConnectionPool

/**
 * A Cohort [HealthCheck] that checks for the number of pending requests to acquire a connection
 * from an R2DBC [ConnectionPool].
 *
 * This is useful to detect when queries are running slowly and causing acquire requests to back up
 * waiting for a connection.
 *
 * The check is considered healthy if the current count of pending acquires is <= [maxPending].
 */
class R2dbcPendingAcquireHealthCheck(
   private val pool: ConnectionPool,
   private val maxPending: Int,
   override val name: String = "r2dbc_pending_acquire",
) : HealthCheck {

   override suspend fun check(): HealthCheckResult = withMetrics(pool) { metrics ->
      val pending = metrics.pendingAcquireSize()
      if (pending <= maxPending) {
         HealthCheckResult.healthy("Pending connection acquires is within threshold [$pending <= $maxPending]")
      } else {
         HealthCheckResult.unhealthy("Pending connection acquires exceeded threshold [$pending > $maxPending]", null)
      }
   }
}
