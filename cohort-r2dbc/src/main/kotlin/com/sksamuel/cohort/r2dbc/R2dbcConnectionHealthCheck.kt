package com.sksamuel.cohort.r2dbc

import com.sksamuel.cohort.HealthCheck
import com.sksamuel.cohort.HealthCheckResult
import com.sksamuel.cohort.HealthStatus
import com.sksamuel.tabby.results.catching
import io.r2dbc.spi.Connection
import io.r2dbc.spi.ConnectionFactory
import io.r2dbc.spi.ValidationDepth
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.reactive.asFlow
import kotlinx.coroutines.reactive.awaitSingle
import kotlinx.coroutines.withTimeoutOrNull
import org.reactivestreams.Subscriber
import org.reactivestreams.Subscription
import reactor.core.publisher.Mono
import reactor.core.scheduler.Schedulers
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * A Cohort [HealthCheck] that checks that a connection can be retrieved from an R2DBC [ConnectionFactory],
 * such as an `io.r2dbc.pool.ConnectionPool`.
 *
 * Uses [Connection.validate] with [ValidationDepth.REMOTE] to check that the connection returned is
 * open and usable. The whole check, including acquiring and closing the connection, is bounded by
 * [timeout]. The check is only healthy if the connection is also closed within that time: a connection
 * that cannot be returned promptly can eventually exhaust a pool, even if it validated successfully.
 * If the close has not finished by the deadline, the check stops waiting and reports unhealthy, but
 * the close keeps running in the background, so the connection may still be returned later. The
 * same applies when the caller cancels the check, for example on a registry timeout: the connection is
 * still closed, but the check does not wait for it.
 *
 * The timeout relies on R2DBC operations being non-blocking, as the R2DBC specification requires.
 * Acquiring the connection, validating it and running the query start on the calling thread, so a
 * driver or pool hook that does blocking work there (for example a pool's postAllocate hook) holds up
 * the check until it finishes, and neither the timeout nor the caller's cancellation can interrupt it.
 * Closing the connection is the exception: it runs on another thread, so a blocking close, such as a
 * slow preRelease hook, does not hold up the check.
 *
 * An optional query can be supplied that will be executed in addition to checking the connection is valid.
 */
class R2dbcConnectionHealthCheck(
   private val factory: ConnectionFactory,
   private val timeout: Duration = 1.seconds,
   private val query: String? = null,
   override val name: String = "r2dbc_connection",
) : HealthCheck {

   override suspend fun check(): HealthCheckResult {
      val start = TimeSource.Monotonic.markNow()
      return catching {
         var conn: Connection? = null
         var closing = false
         try {
            val result = withTimeoutOrNull(timeout) {
               // no suspension point between acquire returning and this assignment, so once the
               // connection is handed over, the finally block below is responsible for closing it
               val c = acquire()
               conn = c
               if (!c.validate(ValidationDepth.REMOTE).awaitSingle()) {
                  return@withTimeoutOrNull HealthCheckResult.unhealthy("Connection is invalid")
               }
               if (query != null) {
                  c.createStatement(query).execute().asFlow().collect { result ->
                     // results must be consumed or the connection may be left in a bad state
                     result.map { _, _ -> Unit }.asFlow().collect { }
                  }
               }
               HealthCheckResult.healthy("Connected to database successfully")
            } ?: HealthCheckResult.unhealthy("Timed out connecting to the database after $timeout")

            val c = conn ?: return@catching result
            closing = true
            // start the close before the timed wait: with no time left (validation or the query used
            // it all up) withTimeoutOrNull skips its block, which would otherwise never close at all
            val pendingClose = close(c)
            val closed = withTimeoutOrNull(timeout - start.elapsedNow()) { pendingClose.await() }
            when {
               // an existing unhealthy result is more specific than a close failure, so keep it
               result.status != HealthStatus.Healthy -> result
               closed == null -> HealthCheckResult.unhealthy("Timed out closing the database connection after $timeout")
               closed.isFailure -> HealthCheckResult.unhealthy("Unable to close the database connection", closed.exceptionOrNull())
               else -> result
            }
         } finally {
            // the check failed or was cancelled before reaching the close above: start the close so
            // the connection is still released, without waiting for it
            if (!closing) conn?.let { close(it) }
         }
      }.getOrElse { HealthCheckResult.unhealthy("Unable to connect to the database", it) }
   }

   /**
    * Acquires a connection from [factory], without leaking it if this coroutine is cancelled.
    *
    * With a plain awaitSingle, the connection can be emitted at the same moment the coroutine is
    * cancelled: awaitSingle then throws, the caller never sees the connection, and nothing closes it.
    * Here the connection is handed over through [ConnectionHandoff], and whichever side loses the
    * race closes it.
    */
   private suspend fun acquire(): Connection {
      val handoff = ConnectionHandoff()
      factory.create().subscribe(handoff)
      try {
         return handoff.connection.await()
      } catch (t: Throwable) {
         handoff.giveUp(t)
         throw t
      }
   }

   /**
    * Receives the connection from [ConnectionFactory.create] and hands it over through [connection].
    *
    * This is a plain reactive-streams [Subscriber] rather than a Reactor lambda subscriber on purpose:
    * once disposed, a lambda subscriber drops an `onNext` that was already in flight, and the
    * connection in it is never closed. Reactive streams allow a publisher to signal after a cancel,
    * so here every connection that arrives once we have given up is closed.
    */
   private inner class ConnectionHandoff : Subscriber<Connection> {

      val connection = CompletableDeferred<Connection>()
      private val subscription = AtomicReference<Subscription?>(null)

      /**
       * Serializes [Subscription.request] and [Subscription.cancel], as reactive streams require,
       * without a lock: [giveUp] never waits for a request in progress, which may be slow, but hands
       * the cancel over to the thread making it.
       */
      private val state = AtomicInteger(NO_SUBSCRIPTION)

      override fun onSubscribe(s: Subscription) {
         // reactive streams rule 2.5: cancel any subscription after the first
         if (!subscription.compareAndSet(null, s)) {
            s.cancel()
            return
         }
         // giveUp ran before the subscription arrived
         if (!state.compareAndSet(NO_SUBSCRIPTION, REQUESTING)) {
            s.cancel()
            return
         }
         s.request(1)
         // giveUp ran during the request and left the cancel to us
         if (!state.compareAndSet(REQUESTING, IDLE)) s.cancel()
      }

      override fun onNext(c: Connection) {
         // fails once we gave up (or for any extra connection), so the connection is ours to close
         if (!connection.complete(c)) close(c)
      }

      override fun onError(t: Throwable) {
         connection.completeExceptionally(t)
      }

      override fun onComplete() {
         // no-op after a connection was received, as the handoff is already complete
         connection.completeExceptionally(NoSuchElementException("ConnectionFactory.create() completed without a connection"))
      }

      /**
       * Stops a still pending acquire. A connection received from now on is closed by [onNext],
       * and one already received but not taken by the caller is closed here.
       */
      fun giveUp(cause: Throwable) {
         // with no subscription yet, or a request in progress, onSubscribe cancels once it sees this
         if (state.getAndSet(CANCELLED) == IDLE) subscription.get()?.cancel()
         if (!connection.completeExceptionally(cause)) closeIfReceived()
      }

      @OptIn(ExperimentalCoroutinesApi::class)
      private fun closeIfReceived() {
         if (connection.getCompletionExceptionOrNull() == null) close(connection.getCompleted())
      }
   }

   /**
    * Starts closing [conn] and returns the outcome of the close.
    *
    * The close is subscribed to independently of the caller, so a caller that stops waiting for the
    * returned [Deferred], whether on its deadline or because it was cancelled, does not cancel the
    * close: a slow close (for example a pool's preRelease hook) can still finish and return the
    * connection later, where cancelling the close could leak it.
    */
   private fun close(conn: Connection): Deferred<Result<Unit>> {
      val closed = CompletableDeferred<Result<Unit>>()
      // run on another thread, both the call to close() (deferred) and the subscription to what it
      // returns (subscribeOn): a close that blocks in either (for example a preRelease hook written as
      // Mono.fromRunnable { ... }) must not block the check's thread, where neither the deadline nor
      // the caller's cancellation could interrupt it
      Mono.defer { Mono.from(conn.close()) }.subscribeOn(Schedulers.boundedElastic()).subscribe(
         { },
         { closed.complete(Result.failure(it)) },
         { closed.complete(Result.success(Unit)) },
      )
      return closed
   }

   private companion object {
      const val NO_SUBSCRIPTION = 0
      const val REQUESTING = 1
      const val IDLE = 2
      const val CANCELLED = 3
   }
}
