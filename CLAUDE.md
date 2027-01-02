# Cohort rules

## Errors
- Catch with tabby `com.sksamuel.tabby.results.catching { }`, never `runCatching` or `catch (t: Throwable)`. `catching` rethrows `VirtualMachineError` (OOM), `ThreadDeath`, `LinkageError`, `InterruptedException`, `CancellationException`.
- Since `catching` rethrows `CancellationException`, handle cancellation explicitly where the code must react to it (cleanup, timeout result).
- Expected, tolerable failure: catch only that exception (e.g. `IOException` on temp-file delete), log, move on.
- `catch (Throwable)` only to clean up and rethrow.
- Fatal errors must reach the caller or handler. Watch outer layers (e.g. `HealthCheckRegistry.run()`) that would swallow what `catching` rethrows.
- Report fatal errors via coroutine machinery (throwing child of a `SupervisorJob` scope), not by calling the thread's uncaught handler directly: that skips ServiceLoader `CoroutineExceptionHandler`s.
- `addSuppressed`: skip when `e === t` (throws `IllegalArgumentException`).
- Keep the original failure. A cleanup error must not replace an earlier, more specific result.
- `InterruptedException`: don't swallow or re-arm the interrupt by hand. Rethrow; `runInterruptible` turns it into cancellation.
- Non-fatal failure inside `check()`: return Unhealthy, don't throw out of it.
- Pass the throwable: `HealthCheckResult.unhealthy(msg, cause)`. Dropping it loses the stack trace.
- Unhealthy messages: say what failed. Tell apart timeout vs error, missing vs error (e.g. topic missing vs describe failed), empty vs none up.
- Cleanup outside the check's contract (e.g. deleting S3 test object): best effort, must not flip the result.

## Timeouts and cancellation
- Suspending calls in a check: let the registry's timeout cancellation propagate. Don't turn it into "Could not connect".
- Every wait gets a bound, cleanup included. No unbounded wait inside `NonCancellable`.
- Waiting on cleanup stays cancellable. Cleanup itself runs independently (own subscription/job) and continues after the caller gives up.
- Start cleanup before any timed wait. If time left is zero or negative, `withTimeoutOrNull` skips its block and cleanup never runs.
- Healthy only if the whole check, close included, finished within its timeout.
- Check with its own `withTimeout`: put `catching` inside it, so errors caused by the timeout's interrupt report as timed out.
- Scopes running independent work use `SupervisorJob`: one failing child must not cancel the others.
- `close()`/shutdown: don't swallow interruption; `finally { job.cancel() }` so an interrupted close still cancels work.
- Docs must not claim more than code guarantees (e.g. "completes within timeout" when it only holds for non-blocking drivers).
- Timeout: catch `TimeoutCancellationException` for a clear "timed out after X" message; rethrow other `CancellationException`s.
- Unit conversions: check what `0` and units mean (JDBC `isValid(0)` waits forever, so coerce to >= 1s; DBCP takes ms not s).

## Blocking
- Never block the calling or coroutine thread. Blocking calls: `runInterruptible` or a dedicated scheduler (`Dispatchers.IO`, Reactor `Schedulers.boundedElastic()`).
- Move both the blocking call and the subscription to its publisher off-thread (`subscribeOn` alone leaves the call itself on the caller).
- Never load large data (heap dumps, files) into memory. Stream from disk.

## Resources
- Close in `finally`, not `.also { }` or after `catching` returns: those skip cancellation and fatal paths.
- Resource delivered during or after cancellation must still be closed. `awaitSingle()` and Reactor lambda subscribers drop late `onNext`; use a cancellation-safe handoff.
- Temp files: delete on every path, including failure.
- Temp file names: unique (UUID).
- Don't create clients you never close. Prefer caller-owned clients (`HttpClient`); never close what the caller owns (e.g. Jedis connections).
- Before relying on a library's lifecycle timing (e.g. "file no longer read once `respond` returns"), check its source.

## Healthy by default is a bug
- Sentinel, NaN, null or missing metric: Unhealthy (`OperatingSystemMXBean` -1.0; `"NaN".toDoubleOrNull()` is `NaN`, not null; every comparison with `NaN` is false).
- Empty input (no checks, empty cluster list): Unhealthy, not vacuously healthy.
- Compare raw values (no `roundToInt`); watch `Int` overflow, off-by-one, divide-by-zero.

## Concurrency
- Per-instance state, not global (e.g. thread factory counters).
- `close()` waits (bounded) for in-flight work, stops launching new work first, deregisters shutdown hooks.

## Reactive Streams
- Follow the spec: serialize `request`/`cancel` (no blocking lock), cancel a second `onSubscribe` (rule 2.5).

## Endpoints
- Binary responses: set `application/octet-stream` explicitly, Ktor and Vert.x. Otherwise wiring may re-serialise as Base64 JSON.
- Keep Ktor and Vert.x endpoints in parity.
- Query params: default to current behaviour; invalid value is 400.
- Bad input is 400, not 500 (unknown log level, bad path param). Validate config (paths, duplicate endpoints).
- Aggregate endpoints: partial success. One failing item (e.g. one pool) must not 500 the whole response.
- Redact secrets (sysprops, `-D`/agent args in vmOptions).
- Info models (`/cohort/*` responses), value can't be supplied: `-1` for numbers (matches JMX), `null` if the field is nullable, `""` for `String`. Never `0`, `false` or a guess. Don't make a field nullable just for this, since that breaks public API.
- Vert.x: don't JSON-serialise `Unit` or already-encoded JSON. Non-verbose health response is `text/plain`.

## Callbacks (subscribers, listeners)
- Record state before calling callbacks, so a callback that throws or hangs can't leave a check green.
- A slow or failing callback must not block fatal-error reporting or other checks.
- Record each result exactly once.

## Tests
- Every fix gets a test that fails without it.
- Cover the hard cases: hanging close, blocking close (not just `Mono.never()`), cancel during acquire, emission after cancel, validation timeout, close error after failed validation, fatal error from a check, slow/hanging callback.
- Assert counts (e.g. `consecutiveFailures == 1`), not just status.
- Memory regressions: forked JVM with small `-Xmx` (and `-XX:+ExitOnOutOfMemoryError`), plus a control showing the old code fails.
- Run `./gradlew :<module>:test` for touched modules. Say in the PR which changes have no tests.
- No sleeps, no tests without assertions, no commented-out tests. Skip OS-specific tests on other OSes.

## New modules and features
- Mirror the closest existing module (e.g. `cohort-r2dbc` follows `cohort-hikari`): naming, argument checks (`require`, e.g. reject `minConnections <= 0`).
- Register in `settings.gradle.kts`; add deps to its version catalog. No unrelated dependency bumps.
- Update README (health check table, endpoints, requirements such as disk space). Not `changelog.md`: release notes live on GitHub releases.
- State limitations in the PR (and README if users hit them).
- Health checks: don't rely on `HealthCheck.name`'s default (class name). Declare `override val name: String = "<snake_case>"` as a constructor param, so multiple instances can be told apart.
- Unhealthy logging: include the cause's stack trace; don't dump every thread's stack.
- Target Java 11 (`buildSrc`). No dependency needing a newer JVM.

## Style
- Comments: brief. None that restate the code.
- Commit messages: what and why. No history or TMI.
- Don't break public API: deprecate, keep behaviour.
- If a break is unavoidable, put `(BREAKING)` in the PR title.
- One fix per PR.
- KDoc matches behaviour (thresholds, boundaries, no copy-paste).
