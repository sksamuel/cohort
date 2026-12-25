package com.sksamuel.cohort.r2dbc

import com.sksamuel.cohort.HealthCheckResult
import io.r2dbc.pool.ConnectionPool
import io.r2dbc.pool.PoolMetrics

/**
 * Runs [f] with the [PoolMetrics] of the given [pool], or returns an unhealthy result if the
 * pool does not expose metrics.
 */
internal inline fun withMetrics(pool: ConnectionPool, f: (PoolMetrics) -> HealthCheckResult): HealthCheckResult {
   val metrics = pool.metrics.orElse(null)
      ?: return HealthCheckResult.unhealthy("Metrics are not available for R2DBC pool $pool", null)
   return f(metrics)
}
