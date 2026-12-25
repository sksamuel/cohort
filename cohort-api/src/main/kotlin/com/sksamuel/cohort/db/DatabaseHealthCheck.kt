package com.sksamuel.cohort.db

import com.sksamuel.cohort.HealthCheck
import com.sksamuel.cohort.HealthCheckResult
import com.sksamuel.tabby.results.catching
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import javax.sql.DataSource

/**
 * A [HealthCheck] that checks that a connection can be established with
 * a [DataSource] and a basic query executed.
 *
 * @deprecated use DatabaseConnectionHealthCheck which supports the JDBC4 isValid method.
 */
@Deprecated("Use DatabaseConnectionHealthCheck")
class DatabaseHealthCheck(
   private val ds: DataSource,
   private val query: String = "SELECT 1",
   override val name: String = "database",
) : HealthCheck {

   override suspend fun check(): HealthCheckResult = catching {
      runInterruptible(Dispatchers.IO) {
         ds.connection.use { conn ->
            conn.createStatement().use { it.executeQuery(query) }
            HealthCheckResult.healthy("Connected to database successfully")
         }
      }
      // Without catching, the most obvious failure mode (DB unreachable, pool exhausted,
      // query error) throws out of check(), so the registry sees an exception rather than the
      // expected Unhealthy result. DatabaseConnectionHealthCheck already wraps the same way.
   }.getOrElse { HealthCheckResult.unhealthy("Unable to connect to the database", it) }
}
