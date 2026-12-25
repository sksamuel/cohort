package com.sksamuel.cohort

import com.sksamuel.cohort.threads.ThreadDeadlockHealthCheck
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.assertions.throwables.shouldThrowAny
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.inspectors.forAll
import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class HealthCheckRegistryTest : FunSpec({

   test("duplicate name should throw error") {
      shouldThrowAny {
         HealthCheckRegistry {
            register(ThreadDeadlockHealthCheck())
            register(ThreadDeadlockHealthCheck())
         }
      }
   }

   class SlowHealthCheck(
      val blocker: AtomicBoolean,
      val callCount: AtomicLong = AtomicLong(0),
   ) : HealthCheck {
      override suspend fun check(): HealthCheckResult {
         callCount.incrementAndGet()
         while (blocker.get()) {
            Thread.sleep(25)
         }
         return HealthCheckResult.healthy("Slow")
      }
   }


   test("slow blocking check should not hold up existing checks") {

      val check1 = SlowHealthCheck(AtomicBoolean(false))
      val check2 = SlowHealthCheck(AtomicBoolean(true))
      val check3 = SlowHealthCheck(AtomicBoolean(false))

      val reg = HealthCheckRegistry {
         register("check1", check1, 1.milliseconds, 1.milliseconds)
         register("check2", check2, 1.milliseconds, 1.milliseconds)
         register("check3", check3, 1.milliseconds, 1.milliseconds)
      }

      eventually(1.seconds) {
         reg.status().apply {
            this.healthy shouldBe false
            this.healthchecks.size shouldBe 3

            this.healthchecks["check1"]?.result?.isHealthy shouldBe true
            this.healthchecks["check2"]?.result?.isHealthy shouldBe false
            this.healthchecks["check3"]?.result?.isHealthy shouldBe true
         }
      }

      delay(5)

      withClue("Check 2 should still be waiting for first run to finish") {
         check2.callCount.get() shouldBe 1
      }

      check1.callCount.get() shouldBeGreaterThan 1
      check3.callCount.get() shouldBeGreaterThan 1

      //Unblock the slow 2nd check
      check2.blocker.set(false)

      eventually(1.seconds) {
         reg.status().apply {
            this.healthy shouldBe true
            this.healthchecks.size shouldBe 3

            this.healthchecks.forAll { it.value.result.isHealthy shouldBe true }
            check2.callCount.get() shouldBeGreaterThan 1
         }
      }
   }

   test("health check should timeout") {
      val reg = HealthCheckRegistry {
         checkTimeout = 100.milliseconds
         register("timeout", {
            delay(500.milliseconds)
            HealthCheckResult.healthy("ok")
         }, 1.milliseconds, 1.milliseconds)
      }
      eventually(1.seconds) {
         reg.status().healthchecks["timeout"]?.result?.status shouldBe HealthStatus.Unhealthy
         reg.status().healthchecks["timeout"]?.result?.message shouldBe "timeout timed out after 100ms"
      }
   }

   test("close() is idempotent and does not throw") {
      // close() removes the JVM shutdown hook so a manually-closed registry can be GC'd.
      // A second close() finds the hook already deregistered — must not throw.
      val reg = HealthCheckRegistry { }
      reg.close()
      reg.close()
   }

   test("fatal error from a check is recorded as unhealthy, reported, and does not stop other checks") {
      val uncaught = ConcurrentLinkedQueue<Throwable>()
      val executor = Executors.newFixedThreadPool(2) { r ->
         Thread(r).apply { setUncaughtExceptionHandler { _, e -> uncaught.add(e) } }
      }
      val fatalCalls = AtomicLong(0)
      val healthy = SlowHealthCheck(AtomicBoolean(false))
      val reg = HealthCheckRegistry(executor.asCoroutineDispatcher()) {
         register("fatal", {
            fatalCalls.incrementAndGet()
            throw LinkageError("boom")
         }, 1.milliseconds, 1.milliseconds)
         register("healthy", healthy, 1.milliseconds, 1.milliseconds)
      }
      try {
         eventually(2.seconds) {
            uncaught.peek().shouldBeInstanceOf<LinkageError>()
            reg.status().healthchecks["fatal"]?.result?.message shouldBe "fatal failed due to java.lang.LinkageError"
            fatalCalls.get() shouldBeGreaterThan 1L
         }
         // The healthy check keeps running after the fatal error.
         val calls = healthy.callCount.get()
         eventually(1.seconds) {
            healthy.callCount.get() shouldBeGreaterThan calls
            reg.status().healthchecks["healthy"]?.result?.isHealthy shouldBe true
         }
      } finally {
         reg.close()
         executor.shutdownNow()
      }
   }

   @Suppress("DEPRECATION")
   listOf<Pair<String, Subscriber>>(
      "times out" to Subscriber { _, _, _ -> withTimeout(1.milliseconds) { delay(1.seconds) } },
      "never returns" to Subscriber { _, _, _ -> awaitCancellation() },
   ).forEach { (desc, subscriber) ->
      test("fatal error from a check is recorded and reported when a subscriber $desc") {
         val uncaught = ConcurrentLinkedQueue<Throwable>()
         val executor = Executors.newFixedThreadPool(2) { r ->
            Thread(r).apply { setUncaughtExceptionHandler { _, e -> uncaught.add(e) } }
         }
         val reg = HealthCheckRegistry(executor.asCoroutineDispatcher()) {
            startUnhealthy = false
            addSubscriber(subscriber)
            register("fatal", { throw LinkageError("boom") }, 1.milliseconds, 1.milliseconds)
         }
         try {
            eventually(2.seconds) {
               uncaught.shouldNotBeEmpty()
               uncaught.forAll { it.shouldBeInstanceOf<LinkageError>() }
               reg.status().healthchecks["fatal"]?.result?.message shouldBe "fatal failed due to java.lang.LinkageError"
            }
         } finally {
            reg.close()
            executor.shutdownNow()
         }
      }
   }

   test("fatal error from a check is recorded once and reaches ServiceLoader and thread handlers") {
      val uncaught = ConcurrentLinkedQueue<Throwable>()
      val executor = Executors.newFixedThreadPool(2) { r ->
         Thread(r).apply { setUncaughtExceptionHandler { _, e -> uncaught.add(e) } }
      }
      val reg = HealthCheckRegistry(executor.asCoroutineDispatcher()) {
         startUnhealthy = false
         // Runs once within the test.
         register("fatal", { throw LinkageError("recorded once") }, 1.milliseconds, 1.hours)
      }
      try {
         eventually(2.seconds) {
            // Matched by message: stack trace recovery may hand the handlers a copy.
            fun reported(errors: Collection<Throwable>) =
               errors.count { it is LinkageError && it.message == "recorded once" }
            reported(uncaught) shouldBe 1
            reported(RecordingCoroutineExceptionHandler.received) shouldBe 1
            reg.status().healthchecks["fatal"]?.consecutiveFailures shouldBe 1
         }
      } finally {
         reg.close()
         executor.shutdownNow()
      }
   }
})
