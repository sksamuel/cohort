package com.sksamuel.cohort.r2dbc

import com.sksamuel.cohort.HealthStatus
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.r2dbc.pool.ConnectionPool
import io.r2dbc.pool.ConnectionPoolConfiguration
import io.r2dbc.spi.ConnectionFactories
import kotlinx.coroutines.reactive.awaitSingle
import java.util.UUID

class R2dbcHealthChecksTest : FunSpec({

   test("connections check is healthy once the pool has warmed up") {
      createPool(initialSize = 1).use { pool ->
         pool.warmup().awaitSingle()
         R2dbcConnectionsHealthCheck(pool, 1).check().status shouldBe HealthStatus.Healthy
      }
   }

   test("connections check is unhealthy when fewer connections than required") {
      createPool(initialSize = 0).use { pool ->
         R2dbcConnectionsHealthCheck(pool, 1).check().status shouldBe HealthStatus.Unhealthy
      }
   }

   test("min idle check") {
      createPool(initialSize = 1).use { pool ->
         pool.warmup().awaitSingle()
         R2dbcMinIdleHealthCheck(pool, 1).check().status shouldBe HealthStatus.Healthy
         R2dbcMinIdleHealthCheck(pool, 2).check().status shouldBe HealthStatus.Unhealthy
      }
   }

   test("pending acquire check") {
      createPool(initialSize = 0).use { pool ->
         R2dbcPendingAcquireHealthCheck(pool, 0).check().status shouldBe HealthStatus.Healthy
         R2dbcPendingAcquireHealthCheck(pool, -1).check().status shouldBe HealthStatus.Unhealthy
      }
   }

   test("connection check is healthy for a valid query") {
      createPool(initialSize = 0).use { pool ->
         R2dbcConnectionHealthCheck(pool, query = "SELECT 1").check().status shouldBe HealthStatus.Healthy
      }
   }

   test("connection check is unhealthy for an invalid query") {
      createPool(initialSize = 0).use { pool ->
         R2dbcConnectionHealthCheck(pool, query = "SELECT * FROM missing_table").check().status shouldBe HealthStatus.Unhealthy
      }
   }

   test("data source manager reports pool info") {
      createPool(initialSize = 1).use { pool ->
         pool.warmup().awaitSingle()
         val info = R2dbcPoolDataSourceManager(pool, "mypool").info().getOrThrow()
         info.name shouldBe "mypool"
         info.totalConnections shouldBe 1
         info.idleConnections shouldBe 1
         info.activeConnections shouldBe 0
         info.maximumPoolSize shouldBe 2
      }
   }
})

private fun createPool(initialSize: Int): ConnectionPool {
   val factory = ConnectionFactories.get("r2dbc:h2:mem:///${UUID.randomUUID()}?DB_CLOSE_DELAY=-1")
   val config = ConnectionPoolConfiguration.builder(factory)
      .initialSize(initialSize)
      .maxSize(2)
      .build()
   return ConnectionPool(config)
}

private inline fun <T> ConnectionPool.use(f: (ConnectionPool) -> T): T =
   try {
      f(this)
   } finally {
      dispose()
   }
