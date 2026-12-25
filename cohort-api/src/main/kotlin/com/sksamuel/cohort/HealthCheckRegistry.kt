@file:Suppress("unused")

package com.sksamuel.cohort

import com.sksamuel.tabby.results.catching
import kotlinx.coroutines.*
import org.slf4j.LoggerFactory
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * A [HealthCheckRegistry] executes [HealthCheck]s based on provided schedules.
 *
 * All executions happen on the provided [CoroutineDispatcher].
 *
 * Individual checks are free to shift the dispatcher onto a [Dispatchers.IO] for IO calls.
 * It is recommended that the provided dispatcher has parallelism limited to 1.
 *
 * @param dispatcher this dispatcher will be used for executing the checks
 */
class HealthCheckRegistry(
   private val dispatcher: CoroutineDispatcher,
) : AutoCloseable {

   // SupervisorJob: a failing child, such as a fatal error report, must not cancel the checks.
   private val scope = CoroutineScope(dispatcher + SupervisorJob())
   private val scheduler = Executors.newScheduledThreadPool(1, NamedThreadFactory("cohort-healthcheck-scheduler"))

   private val checks = ConcurrentHashMap<String, HealthCheck>()
   private val statuses = ConcurrentHashMap<String, HealthCheckStatus>()
   private val jobs = ConcurrentHashMap<String, Job>()

   private val logger = LoggerFactory.getLogger(HealthCheckRegistry::class.java)
   private val subscribers = ConcurrentHashMap.newKeySet<Subscriber>()
   private val listeners = ConcurrentHashMap.newKeySet<Listener>()

   // @Volatile so the value written by the configure { } block on the thread that built the
   // registry is visible to coroutines running on the worker dispatcher. Without it the JMM
   // does not guarantee a happens-before edge, so checkTimeout could be read as the constructor
   // default for an indeterminate period.
   @Volatile var startUnhealthy: Boolean = true
   @Volatile var logUnhealthy: Boolean = true
   @Volatile var checkTimeout: Duration = 10.seconds

   private val shutdownHook = Thread {
      logger.info("Cohort HealthCheckRegistry shutdown hook is executing")
      close()
   }

   init {
      Runtime.getRuntime().addShutdownHook(shutdownHook)
   }

   companion object {
      val DEFAULT_INTERVAL = 5.seconds

      operator fun invoke(
         configure: HealthCheckRegistry.() -> Unit
      ): HealthCheckRegistry = invoke(Dispatchers.Default, configure)

      @Deprecated("Use HealthCheckRegistry() or HealthCheckRegistry(dispatcher) and invoke startUnhealthy/logUnhealthy inside the configuration block")
      operator fun invoke(
         dispatcher: CoroutineDispatcher,
         startUnhealthy: Boolean = true,
         logUnhealthy: Boolean = true,
         configure: HealthCheckRegistry.() -> Unit
      ): HealthCheckRegistry {
         val registry = HealthCheckRegistry(dispatcher)
         registry.startUnhealthy = startUnhealthy
         registry.logUnhealthy = logUnhealthy
         registry.configure()
         return registry
      }

      operator fun invoke(
         dispatcher: CoroutineDispatcher,
         configure: HealthCheckRegistry.() -> Unit
      ): HealthCheckRegistry {
         val registry = HealthCheckRegistry(dispatcher)
         registry.configure()
         return registry
      }
   }

   /**
    * Adds a [HealthCheck] to this registry using the [DEFAULT_INTERVAL] for both initial delay and intervals.
    * The name used for this check is the default name supplied by the healthcheck instance.
    */
   fun register(
      check: HealthCheck,
   ): HealthCheckRegistry = register(check.name, check)

   /**
    * Adds a [HealthCheck] to this registry, with the specified [name], using the [DEFAULT_INTERVAL]
    * for both initial delay and intervals.
    *
    * @param name the name is associated with the [check] in the output json. By supplying a custom
    *             name, the same check can be registered multiple times. No healthcheck can be registered
    *             more than once with a repeated name.
    */
   fun register(
      name: String,
      check: HealthCheck,
   ): HealthCheckRegistry = register(name, check, DEFAULT_INTERVAL, DEFAULT_INTERVAL)

   /**
    * Adds a [HealthCheck] to this registry using the given [delay] for both initial delay and intervals.
    * The name used for this check is the default name supplied by the healthcheck instance.
    */
   @Deprecated(
      "Use register(check, initialDelay, checkInterval) to be explicit",
      ReplaceWith("register(check, delay, delay)")
   )
   fun register(
      check: HealthCheck,
      delay: Duration,
   ): HealthCheckRegistry = register(check.name, check, delay, delay)

   fun register(
      check: HealthCheck,
      initialDelay: Duration,
      checkInterval: Duration,
   ): HealthCheckRegistry = register(check.name, check, initialDelay, checkInterval)

   /**
    * Adds a new [HealthCheck] to this registry, with the specified [name], using the given [delay]
    * for both initial delay and intervals.
    *
    * @param name the name is associated with the [check] in the output json. By supplying a custom
    *             name, the same check can be registered multiple times. No healthcheck can be registered
    *             more than once with a repeated (or default) name.
    */
   @Deprecated(
      "Use register(name, check, initialDelay, checkInterval) to be explicit",
      ReplaceWith("register(name, check, delay, delay)")
   )
   fun register(
      name: String,
      check: HealthCheck,
      delay: Duration,
   ): HealthCheckRegistry = register(name, check, delay, delay)

   /**
    * Adds a new [HealthCheck] to this registry with the given schedule.
    *
    * @param name the name is associated with the [check] in the output json. By supplying a custom
    *             name, the same check can be registered multiple times. No healthcheck can be registered
    *             more than once with a repeated (or default) name.
    */
   fun register(
      name: String,
      check: HealthCheck,
      initialDelay: Duration,
      checkInterval: Duration,
   ): HealthCheckRegistry {

      // Atomic check-and-insert. Using containsKey then putIfAbsent left a TOCTOU window where
      // two concurrent register() calls with the same name could both pass the contains check,
      // schedule independent jobs, and silently share the first-stored HealthCheck.
      if (checks.putIfAbsent(name, check) != null) error("Check $name already registered")

      listeners.forEach { it.registered(name, initialDelay, checkInterval) }

      if (startUnhealthy) {
         statuses[name] =
            HealthCheckStatus(0, 0, Instant.now(), HealthCheckResult.unhealthy("Not yet executed", null))
      }

      scheduler.scheduleWithFixedDelay(
         {
            // Atomic check-and-replace via compute(). The previous read-modify-write was
            // racy: the launched coroutine's tail `jobs.remove(name)` runs on a different
            // dispatcher thread than the scheduler, so the scheduler could observe a
            // not-yet-removed completed Job, see `!isActive`, overwrite the slot with a new
            // launch, and then the previous launch's tail would `remove(name)` the
            // *successor* job — leaving the active job invisible to the guard. Subsequent
            // ticks would then pile up parallel runs because `jobs[name]` was null.
            // Use value-keyed remove(name, self) inside the coroutine so a launch only ever
            // removes its own entry.
            jobs.compute(name) { _, prev ->
               if (prev == null || !prev.isActive) {
                  scope.launch {
                     val self = coroutineContext[Job]
                     try {
                        run(name)
                     } finally {
                        if (self != null) jobs.remove(name, self) else jobs.remove(name)
                     }
                  }
               } else {
                  logger.debug("Check $name is still running. Skipping rescheduling to avoid pileup")
                  prev
               }
            }
         },
         initialDelay.inWholeMilliseconds,
         checkInterval.inWholeMilliseconds,
         TimeUnit.MILLISECONDS,
      )

      return this
   }

   private suspend fun run(name: String) {
      val check = checks[name] ?: return
      var fatal: Throwable? = null
      val result = try {
         withTimeout(checkTimeout) {
            check.check()
         }
      } catch (timeout: TimeoutCancellationException) {
         // Distinguish a checkTimeout firing from a generic exception so operators see a
         // clear "timed out after Xs" message instead of "failed due to TimeoutCancellationException".
         HealthCheckResult.unhealthy("$name timed out after $checkTimeout", timeout)
      } catch (cancel: CancellationException) {
         // The enclosing scope was cancelled (e.g. registry.close()). Don't convert this into
         // a fake "unhealthy" status — propagate so structured concurrency works correctly.
         throw cancel
      } catch (t: Throwable) {
         if (t.isFatal()) fatal = t
         HealthCheckResult.unhealthy("$name failed due to ${t.javaClass.name}", t)
      }
      // Recorded and reported before the callbacks, which may throw or never return.
      record(name, result)
      fatal?.let { error ->
         // A failing child of the supervisor scope goes through the coroutine exception handlers
         // (ServiceLoader ones included), then the thread's. UNDISPATCHED runs it right here.
         scope.launch(start = CoroutineStart.UNDISPATCHED) { throw error }
      }
      notify(name, check, result)
   }

   private fun record(name: String, result: HealthCheckResult) {
      when (result.status) {
         HealthStatus.Healthy -> success(name, result)
         HealthStatus.Unhealthy -> failure(name, result)
      }
   }

   private suspend fun notify(name: String, check: HealthCheck, result: HealthCheckResult) {
      notifySubscribers(name, check, result)
      notifyListeners(name, result)
   }

   private fun success(name: String, result: HealthCheckResult) {
      // compute() makes the read-modify-write atomic so two concurrent runs of the same check
      // (possible if the scheduler launches one before the previous tail removed itself from
      // the jobs map) cannot lose updates to consecutiveSuccesses.
      statuses.compute(name) { _, previous ->
         val successes = if (previous == null) 1 else previous.consecutiveSuccesses + 1
         HealthCheckStatus(
            consecutiveSuccesses = successes,
            consecutiveFailures = 0, // reset to 0 when we have a success
            timestamp = Instant.now(),
            result = result
         )
      }
   }

   private fun failure(name: String, result: HealthCheckResult) {
      val updated = statuses.compute(name) { _, previous ->
         val failures = if (previous == null) 1 else previous.consecutiveFailures + 1
         HealthCheckStatus(
            consecutiveSuccesses = 0, // reset to 0 when we have a failure
            consecutiveFailures = failures,
            timestamp = Instant.now(),
            result = result
         )
      }
      if (logUnhealthy && updated != null) {
         logger.warn("HealthCheck $name reported ${updated.consecutiveFailures} failures $result")
      }
   }

   /**
    * Returns the [ServiceHealth] of the system.
    *
    * A service is considered healthy if all the healthchecks are in healthy state.
    */
   fun status(): ServiceHealth {
      // Iterable.all { } returns true on an empty collection. Without an isNotEmpty() guard, a
      // registry with no health checks (or one whose statuses were never populated because
      // startUnhealthy = false and no checks have run yet) reports the service as healthy with
      // an empty payload — a silent green liveness probe with no underlying signal.
      val healthy = statuses.isNotEmpty() && statuses.values.all { it.result.isHealthy }
      return ServiceHealth(healthy, statuses.toMap())
   }

   /**
    * Adds a [Subscriber] to this registry, which will be invoked each time a health check is invoked.
    */
   @Deprecated("Use the new Listener interface with more callbacks. Deprecated in 2.3.0")
   fun addSubscriber(subscriber: Subscriber) {
      subscribers.add(subscriber)
   }

   /**
    * Adds a [Listener] to this registry.
    */
   fun addListener(listener: Listener) {
      listeners.add(listener)
   }

   private suspend fun notifySubscribers(name: String, check: HealthCheck, result: HealthCheckResult) {
      subscribers.forEach {
         catching {
            it.invoke(name, check, result)
         }.onFailure { logger.warn("Error notifying subscriber of health check $name", it) }
      }
   }

   private fun notifyListeners(name: String, result: HealthCheckResult) {
      listeners.forEach {
         catching {
            it.invoked(name, result)
         }.onFailure { logger.warn("Error notifying listener of health check '$name'", it) }
      }
   }

   override fun close() {
      // Deregister the shutdown hook so a manually-closed registry can be GC'd. If close() was
      // invoked from inside the hook, removeShutdownHook throws IllegalStateException because
      // shutdown is in progress — tolerate that.
      catching { Runtime.getRuntime().removeShutdownHook(shutdownHook) }
      // Order matters: stop the scheduler first so no NEW launches happen, then cancel the
      // scope and wait for in-flight coroutines to actually finish. The previous order ran
      // `scope.cancel()` then `scheduler.shutdown()`, leaving a window where a scheduler tick
      // could still observe an active scope. And `scope.cancel()` is fire-and-forget —
      // without joining, `close()` returned while real health-check work (JDBC isValid,
      // HTTP requests on Dispatchers.IO) was still running, racing with the caller's own
      // resource teardown.
      scheduler.shutdown()
      val job = scope.coroutineContext.job
      try {
         val schedulerTerminated = scheduler.awaitTermination(5, TimeUnit.SECONDS)
         if (!schedulerTerminated) logger.warn("Cohort scheduler did not terminate within 5s of close()")
         // Cancel and join in-flight coroutines so the caller can rely on close() being a barrier.
         // Bounded by 5s so a misbehaved check can't hang the JVM forever.
         runBlocking {
            withTimeoutOrNull(5_000) {
               job.cancelAndJoin()
            } ?: logger.warn("Cohort registry coroutines did not terminate within 5s of close()")
         }
      } finally {
         // An interrupted wait must still cancel the checks.
         job.cancel()
      }
   }
}

// The errors tabby's catching rethrows, other than cancellation, which run() handles first.
@Suppress("DEPRECATION")
private fun Throwable.isFatal(): Boolean =
   this is VirtualMachineError || this is ThreadDeath || this is LinkageError || this is InterruptedException

@Deprecated("Use the new Listener interface with more callbacks. Deprecated in 2.3.0")
fun interface Subscriber {
   suspend fun invoke(name: String, check: HealthCheck, result: HealthCheckResult)
}

interface Listener {
   fun invoked(name: String, result: HealthCheckResult)
   fun registered(name: String, initialDelay: Duration, checkInterval: Duration)
}

/**
 * Tracks the health for an individual [HealthCheck].
 */
data class HealthCheckStatus(
   val consecutiveSuccesses: Int,
   val consecutiveFailures: Int,
   val timestamp: Instant, // time the health check was last queried
   val result: HealthCheckResult, // result of the last invocation
)

/**
 * A service is considered healthy if all the healthchecks are in healthy state.
 */
data class ServiceHealth(
   val healthy: Boolean,
   val healthchecks: Map<String, HealthCheckStatus>
)

/**
 * Branches on [ServiceHealth.healthy]. The two lambdas have identical signatures, so callers
 * must use named arguments to avoid swapping them — convention elsewhere (e.g. `Result.fold`)
 * is success-first, but this function is unhealthy-first, so positional callers following the
 * standard convention would silently invert behavior. Naming is enforced via deprecation.
 */
@Deprecated(
   "Use named arguments — the two lambdas have identical signatures so positional calls can " +
      "silently invert behavior. Prefer `if (health.healthy) ... else ...` for clarity.",
)
fun <A> ServiceHealth.fold(
   ifUnhealthy: (Map<String, HealthCheckStatus>) -> A,
   ifHealthy: (Map<String, HealthCheckStatus>) -> A
): A {
   return when (healthy) {
      true -> ifHealthy(healthchecks)
      false -> ifUnhealthy(healthchecks)
   }
}
