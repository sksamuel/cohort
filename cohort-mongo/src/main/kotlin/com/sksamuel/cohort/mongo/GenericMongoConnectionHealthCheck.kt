package com.sksamuel.cohort.mongo

import com.sksamuel.cohort.HealthCheck
import com.sksamuel.cohort.HealthCheckResult
import com.sksamuel.tabby.results.catching
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.seconds

class GenericMongoConnectionHealthCheck(
   override val name: String = "mongo_connection",
   private val listDatabaseNames: suspend () -> List<String>,
) : HealthCheck {

  override suspend fun check(): HealthCheckResult {
    return try {
      withTimeout(5.seconds) {
        // Inside withTimeout, so errors caused by the timeout's interrupt report as a timeout.
        catching {
          val dbs = listDatabaseNames()
          HealthCheckResult.healthy("Connected to mongo instance (${dbs.size} databases)")
        }.getOrElse { t ->
          HealthCheckResult.unhealthy("Could not connect to mongo instance", t)
        }
      }
    } catch (t: TimeoutCancellationException) {
      HealthCheckResult.unhealthy("Could not connect to mongo instance (timed out)", t)
    }
  }
}
