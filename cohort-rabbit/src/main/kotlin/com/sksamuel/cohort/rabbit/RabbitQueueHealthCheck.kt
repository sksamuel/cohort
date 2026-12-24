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

/**
 * A Cohort [HealthCheck] for RabbitMQ queue access. This health check will perform a
 * passive queue declaration which simply checks that the queue is reachable and exists.
 * It will not create the queue.
 *
 */
class RabbitQueueHealthCheck(
   private val factory: ConnectionFactory,
   private val queue: String,
   override val name: String = "rabbit_queue",
) : HealthCheck {

   override suspend fun check(): HealthCheckResult {
      return try {
         withTimeout(5.seconds) {
            // Inside withTimeout, so errors caused by the timeout's interrupt report as a timeout.
            catching {
               runInterruptible(Dispatchers.IO) {
                  factory.newConnection().use { conn ->
                     conn.createChannel().use { channel ->
                        channel.queueDeclarePassive(queue)
                        HealthCheckResult.healthy("Confirmed connection to RabbitMQ queue $queue")
                     }
                  }
               }
            }.getOrElse { t ->
               HealthCheckResult.unhealthy("Could not connect to RabbitMQ, or queue does not exist $queue", t)
            }
         }
      } catch (t: TimeoutCancellationException) {
         HealthCheckResult.unhealthy("Could not connect to RabbitMQ queue $queue (timed out)", t)
      }
   }
}
