package com.sksamuel.cohort.rabbit

import com.rabbitmq.client.ConnectionFactory
import com.sksamuel.cohort.HealthCheck
import com.sksamuel.cohort.HealthCheckResult
import com.sksamuel.tabby.results.catching
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.seconds

class RabbitConnectionHealthCheck(
   private val factory: ConnectionFactory,
   override val name: String = "rabbit_connection",
) : HealthCheck {

   override suspend fun check(): HealthCheckResult {
      return try {
         withTimeout(5.seconds) {
            // Inside withTimeout, so errors caused by the timeout's interrupt report as a timeout.
            catching {
               runInterruptible(Dispatchers.IO) {
                  factory.newConnection().use {
                     HealthCheckResult.healthy("Connected to rabbit instance")
                  }
               }
            }.getOrElse { t ->
               HealthCheckResult.unhealthy("Could not connect to rabbit instance", t)
            }
         }
      } catch (t: TimeoutCancellationException) {
         HealthCheckResult.unhealthy("Could not connect to rabbit instance (timed out)", t)
      }
   }
}
