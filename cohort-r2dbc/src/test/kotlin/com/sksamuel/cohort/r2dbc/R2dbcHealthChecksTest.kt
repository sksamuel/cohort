package com.sksamuel.cohort.r2dbc

import com.sksamuel.cohort.HealthStatus
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.r2dbc.pool.ConnectionPool
import io.r2dbc.pool.ConnectionPoolConfiguration
import io.r2dbc.spi.ConnectionFactories
import io.r2dbc.spi.Connection
import io.r2dbc.spi.ConnectionFactory
import io.r2dbc.spi.ConnectionFactoryMetadata
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.matchers.nulls.shouldNotBeNull
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.reactive.awaitSingle
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.reactivestreams.Publisher
import org.reactivestreams.Subscriber
import org.reactivestreams.Subscription
import reactor.core.publisher.Mono
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.util.UUID
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.concurrent.thread
import kotlin.time.measureTime
import kotlin.time.measureTimedValue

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

   test("connection check is unhealthy, within its timeout, when closing the connection hangs") {
      createPool(initialSize = 0).use { pool ->
         val real = pool.create().awaitSingle()
         try {
            val factory = proxyFactory(pool, real) { name -> if (name == "close") Mono.never<Void>() else null }
            val (result, elapsed) = measureTimedValue {
               // guard so a regression fails the test instead of hanging the build
               withTimeout(5.seconds) {
                  R2dbcConnectionHealthCheck(factory, timeout = 500.milliseconds).check()
               }
            }
            result.status shouldBe HealthStatus.Unhealthy
            result.message shouldBe "Timed out closing the database connection after 500ms"
            elapsed shouldBeLessThan 2.seconds
         } finally {
            Mono.from(real.close()).block()
         }
      }
   }

   test("connection check does not hold up a cancelled caller when closing the connection hangs") {
      createPool(initialSize = 0).use { pool ->
         val real = pool.create().awaitSingle()
         try {
            val factory = proxyFactory(pool, real) { name -> if (name == "close") Mono.never<Void>() else null }
            val (result, elapsed) = measureTimedValue {
               // the caller's deadline (like the registry's timeout) is much shorter than the check's own
               withTimeoutOrNull(300.milliseconds) {
                  R2dbcConnectionHealthCheck(factory, timeout = 5.seconds).check()
               }
            }
            result shouldBe null
            elapsed shouldBeLessThan 2.seconds
         } finally {
            Mono.from(real.close()).block()
         }
      }
   }

   test("connection check keeps the validation failure when the close then fails") {
      createPool(initialSize = 0).use { pool ->
         val real = pool.create().awaitSingle()
         try {
            val factory = proxyFactory(pool, real) { name ->
               when (name) {
                  "validate" -> Mono.just(false)
                  "close" -> Mono.error<Void>(RuntimeException("boom"))
                  else -> null
               }
            }
            val result = R2dbcConnectionHealthCheck(factory).check()
            result.status shouldBe HealthStatus.Unhealthy
            result.message shouldBe "Connection is invalid"
         } finally {
            Mono.from(real.close()).block()
         }
      }
   }

   test("connection check is unhealthy when the close fails") {
      createPool(initialSize = 0).use { pool ->
         val real = pool.create().awaitSingle()
         try {
            val factory = proxyFactory(pool, real) { name ->
               if (name == "close") Mono.error<Void>(RuntimeException("boom")) else null
            }
            val result = R2dbcConnectionHealthCheck(factory).check()
            result.status shouldBe HealthStatus.Unhealthy
            result.message shouldBe "Unable to close the database connection"
         } finally {
            Mono.from(real.close()).block()
         }
      }
   }

   test("connection check closes a connection delivered as the check is cancelled") {
      createPool(initialSize = 0).use { pool ->
         val real = pool.create().awaitSingle()
         try {
            val closed = AtomicBoolean(false)
            lateinit var job: Job
            val conn = proxyConnection(real) { name ->
               if (name == "close") Mono.fromRunnable<Void> { closed.set(true) } else null
            }
            // cancels the check at the moment the connection is emitted, so the emission races
            // with the cancellation
            val factory = object : ConnectionFactory {
               override fun create(): Publisher<out Connection> = Mono.fromCallable {
                  job.cancel()
                  conn
               }
               override fun getMetadata(): ConnectionFactoryMetadata = pool.metadata
            }
            job = launch { R2dbcConnectionHealthCheck(factory).check() }
            job.join()
            eventually(2.seconds) { closed.get() shouldBe true }
         } finally {
            Mono.from(real.close()).block()
         }
      }
   }

   test("connection check closes the connection when validation uses up the whole timeout") {
      createPool(initialSize = 0).use { pool ->
         val real = pool.create().awaitSingle()
         try {
            val closed = AtomicBoolean(false)
            val factory = proxyFactory(pool, real) { name ->
               when (name) {
                  "validate" -> Mono.never<Boolean>()
                  "close" -> Mono.fromRunnable<Void> { closed.set(true) }
                  else -> null
               }
            }
            val result = R2dbcConnectionHealthCheck(factory, timeout = 300.milliseconds).check()
            result.message shouldBe "Timed out connecting to the database after 300ms"
            eventually(2.seconds) { closed.get() shouldBe true }
         } finally {
            Mono.from(real.close()).block()
         }
      }
   }

   test("connection check closes a connection emitted after the check was cancelled") {
      createPool(initialSize = 0).use { pool ->
         val real = pool.create().awaitSingle()
         try {
            val closes = AtomicInteger(0)
            val conn = proxyConnection(real) { name ->
               if (name == "close") Mono.fromRunnable<Void> { closes.incrementAndGet() } else null
            }
            // a publisher that keeps the subscriber and only emits when told to, which reactive
            // streams allow even after the subscription has been cancelled
            val subscriber = AtomicReference<Subscriber<in Connection>?>(null)
            val cancelled = AtomicBoolean(false)
            val factory = object : ConnectionFactory {
               override fun create(): Publisher<out Connection> = Publisher { s ->
                  s.onSubscribe(object : Subscription {
                     override fun request(n: Long) {}
                     override fun cancel() = cancelled.set(true)
                  })
                  subscriber.set(s)
               }
               override fun getMetadata(): ConnectionFactoryMetadata = pool.metadata
            }
            val job = launch { R2dbcConnectionHealthCheck(factory, timeout = 5.seconds).check() }
            eventually(2.seconds) { subscriber.get().shouldNotBeNull() }
            job.cancelAndJoin()
            cancelled.get() shouldBe true
            // the connection arrives after the check gave up and cancelled its subscription
            subscriber.get()!!.onNext(conn)
            eventually(2.seconds) { closes.get() shouldBe 1 }
         } finally {
            Mono.from(real.close()).block()
         }
      }
   }

   test("connection check is unhealthy, within its timeout, when closing the connection blocks its thread") {
      createPool(initialSize = 0).use { pool ->
         val real = pool.create().awaitSingle()
         try {
            // like a preRelease hook doing blocking work when subscribed to
            val factory = proxyFactory(pool, real) { name ->
               if (name == "close") Mono.fromRunnable<Void> { Thread.sleep(2000) } else null
            }
            val (result, elapsed) = measureTimedValue {
               R2dbcConnectionHealthCheck(factory, timeout = 300.milliseconds).check()
            }
            result.message shouldBe "Timed out closing the database connection after 300ms"
            elapsed shouldBeLessThan 1500.milliseconds
         } finally {
            Mono.from(real.close()).block()
         }
      }
   }

   test("connection check is unhealthy, within its timeout, when the call to close blocks") {
      createPool(initialSize = 0).use { pool ->
         val real = pool.create().awaitSingle()
         try {
            // blocks in close() itself, before returning its publisher
            val factory = proxyFactory(pool, real) { name ->
               if (name == "close") {
                  Thread.sleep(2000)
                  Mono.empty<Void>()
               } else null
            }
            val (result, elapsed) = measureTimedValue {
               R2dbcConnectionHealthCheck(factory, timeout = 300.milliseconds).check()
            }
            result.message shouldBe "Timed out closing the database connection after 300ms"
            elapsed shouldBeLessThan 1500.milliseconds
         } finally {
            Mono.from(real.close()).block()
         }
      }
   }

   test("connection check never cancels its subscription while a request is in progress") {
      createPool(initialSize = 0).use { pool ->
         val inRequest = AtomicBoolean(false)
         val requestEntered = CountDownLatch(1)
         val overlapped = AtomicBoolean(false)
         val cancelled = AtomicBoolean(false)
         // calls onSubscribe on its own thread, with a request that takes a while
         val factory = object : ConnectionFactory {
            override fun create(): Publisher<out Connection> = Publisher { s ->
               thread {
                  s.onSubscribe(object : Subscription {
                     override fun request(n: Long) {
                        inRequest.set(true)
                        requestEntered.countDown()
                        Thread.sleep(500)
                        inRequest.set(false)
                     }

                     override fun cancel() {
                        if (inRequest.get()) overlapped.set(true)
                        cancelled.set(true)
                     }
                  })
               }
            }
            override fun getMetadata(): ConnectionFactoryMetadata = pool.metadata
         }
         val job = launch { R2dbcConnectionHealthCheck(factory, timeout = 5.seconds).check() }
         eventually(2.seconds) { requestEntered.await(0, TimeUnit.MILLISECONDS) shouldBe true }
         // cancelling must not wait for the slow request either
         measureTime { job.cancelAndJoin() } shouldBeLessThan 300.milliseconds
         eventually(2.seconds) { cancelled.get() shouldBe true }
         overlapped.get() shouldBe false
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

/**
 * A wrapper around [real] where methods for which [override] returns non-null return that value instead.
 */
private fun proxyConnection(real: Connection, override: (String) -> Any?): Connection =
   Proxy.newProxyInstance(Connection::class.java.classLoader, arrayOf(Connection::class.java)) { _, method, args ->
      override(method.name) ?: try {
         method.invoke(real, *(args ?: emptyArray()))
      } catch (e: InvocationTargetException) {
         throw e.targetException
      }
   } as Connection

/**
 * A [ConnectionFactory] always returning a [proxyConnection] around [real].
 */
private fun proxyFactory(pool: ConnectionPool, real: Connection, override: (String) -> Any?): ConnectionFactory {
   val conn = proxyConnection(real, override)
   return object : ConnectionFactory {
      override fun create(): Publisher<out Connection> = Mono.just(conn)
      override fun getMetadata(): ConnectionFactoryMetadata = pool.metadata
   }
}

private inline fun <T> ConnectionPool.use(f: (ConnectionPool) -> T): T =
   try {
      f(this)
   } finally {
      dispose()
   }
