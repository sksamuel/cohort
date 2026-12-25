package com.sksamuel.cohort.r2dbc

import com.sksamuel.cohort.HealthCheck
import com.sksamuel.cohort.HealthCheckResult
import com.sksamuel.tabby.results.catching
import io.r2dbc.spi.Connection
import io.r2dbc.spi.ConnectionFactory
import io.r2dbc.spi.ValidationDepth
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.reactive.asFlow
import kotlinx.coroutines.reactive.awaitFirstOrNull
import kotlinx.coroutines.reactive.awaitSingle
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * A Cohort [HealthCheck] that checks that a connection can be retrieved from an R2DBC [ConnectionFactory],
 * such as an `io.r2dbc.pool.ConnectionPool`.
 *
 * Uses [Connection.validate] with [ValidationDepth.REMOTE] to check that the connection returned is
 * open and usable. The whole check, including acquiring the connection, must complete within [timeout].
 *
 * An optional query can be supplied that will be executed in addition to checking the connection is valid.
 */
class R2dbcConnectionHealthCheck(
   private val factory: ConnectionFactory,
   private val timeout: Duration = 1.seconds,
   private val query: String? = null,
   override val name: String = "r2dbc_connection",
) : HealthCheck {

   override suspend fun check(): HealthCheckResult = catching {
      withTimeoutOrNull(timeout) {
         val conn = factory.create().awaitSingle()
         try {
            if (!conn.validate(ValidationDepth.REMOTE).awaitSingle()) {
               return@withTimeoutOrNull HealthCheckResult.unhealthy("Connection is invalid")
            }
            if (query != null) {
               conn.createStatement(query).execute().asFlow().collect { result ->
                  // results must be consumed or the connection may be left in a bad state
                  result.map { _, _ -> Unit }.asFlow().collect { }
               }
            }
            HealthCheckResult.healthy("Connected to database successfully")
         } finally {
            withContext(NonCancellable) { conn.close().awaitFirstOrNull() }
         }
      } ?: HealthCheckResult.unhealthy("Timed out connecting to the database after $timeout")
   }.getOrElse { HealthCheckResult.unhealthy("Unable to connect to the database", it) }
}
