package com.sksamuel.cohort.endpoints

import com.sksamuel.cohort.CohortConfigAttributeKey
import com.sksamuel.cohort.gc.getGcInfo
import com.sksamuel.cohort.heap.writeHeapDump
import com.sksamuel.cohort.jvm.getJvmDetails
import com.sksamuel.cohort.logging.LogInfo
import com.sksamuel.cohort.memory.getMemoryInfo
import com.sksamuel.cohort.os.getOperatingSystem
import com.sksamuel.cohort.system.getSysProps
import com.sksamuel.cohort.threads.getThreadDump
import com.sksamuel.tabby.results.catching
import com.sksamuel.tabby.results.sequence
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.call
import io.ktor.server.application.log
import io.ktor.server.http.content.LocalPathContent
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.application
import io.ktor.server.routing.get
import io.ktor.server.routing.put
import io.ktor.server.util.getOrFail
import java.io.IOException
import java.time.ZoneOffset
import kotlin.io.path.deleteIfExists

fun Route.cohort(configure: CohortConfiguration.() -> Unit = {}) {

   val config = this.application.attributes.getOrNull(CohortConfigAttributeKey) ?: CohortConfiguration()
   config.configure()

   if (config.heapDump) {
      get("${config.endpointPrefix}/heapdump") {
         // ?live=false skips the forced full GC and dumps unreachable objects too.
         val liveParam = call.request.queryParameters["live"]
         val live = if (liveParam == null) true else liveParam.toBooleanStrictOrNull()
         if (live == null) {
            call.respondText("live must be true or false", ContentType.Text.Plain, HttpStatusCode.BadRequest)
            return@get
         }
         // Stream the dump from disk. Reading it into a ByteArray needs as much free heap as
         // the dump itself, so it threw OutOfMemoryError exactly when a dump is most wanted.
         writeHeapDump(live).fold(
            { path ->
               try {
                  // An explicit OctetStream content type stops ContentNegotiation (Jackson,
                  // kotlinx.serialization, etc.) from touching the response; OutgoingContent
                  // is always sent as is.
                  call.respond(LocalPathContent(path, ContentType.Application.OctetStream))
               } finally {
                  // respond suspends until the engine has copied the whole file into the
                  // response channel (BaseApplicationResponse.respondFromChannel), so the file
                  // is no longer read once it returns. The ResponseSent hook fires at the
                  // same point, so a hook would not delete any later.
                  // Catch only IOException, the failure we expect and can live with (a leaked
                  // temp file). Fatal errors such as OutOfMemoryError must propagate.
                  try {
                     path.deleteIfExists()
                  } catch (e: IOException) {
                     call.application.log.warn("Could not delete heap dump file $path", e)
                  }
               }
            },
            { call.respondText(it.stackTraceToString(), ContentType.Text.Plain, HttpStatusCode.InternalServerError) },
         )
      }
   }

   if (config.memory) {
      get("${config.endpointPrefix}/memory") {
         getMemoryInfo().fold(
            { call.respondText(it.toJson(), ContentType.Application.Json, HttpStatusCode.OK) },
            { call.respondText(it.stackTraceToString(), ContentType.Text.Plain, HttpStatusCode.InternalServerError) },
         )
      }
   }

   config.dataSources.let { dsm ->
      if (dsm.isNotEmpty()) {
         get("${config.endpointPrefix}/datasources") {
            // Return per-pool results. Previously the endpoint called `.sequence()` which
            // collapses to a single Result.failure if ANY pool fails — operators trying to
            // diagnose one broken pool lost visibility into the other healthy ones.
            // `getOrNull()` returns null for failed pools so the JSON shape includes them
            // explicitly rather than silently dropping; succeeds with 200 always.
            val infos = dsm.map { it.info().getOrNull() }
            call.respondText(infos.toJson(), ContentType.Application.Json, HttpStatusCode.OK)
         }
      }
   }

   config.migrations?.let { m ->
      get("${config.endpointPrefix}/dbmigration") {
         m.migrations().fold(
            { call.respondText(it.toJson(), ContentType.Application.Json, HttpStatusCode.OK) },
            { call.respondText(it.stackTraceToString(), ContentType.Text.Plain, HttpStatusCode.InternalServerError) },
         )
      }
   }

   config.logManager?.let { manager ->

      get("${config.endpointPrefix}/logging") {
         catching {
            val levels = manager.levels()
            val loggers = manager.loggers()
            LogInfo(levels, loggers).toJson()
         }.fold(
            { call.respondText(it, ContentType.Application.Json, HttpStatusCode.OK) },
            { call.respondText(it.stackTraceToString(), ContentType.Text.Plain, HttpStatusCode.InternalServerError) },
         )
      }

      put("${config.endpointPrefix}/logging/{name}/{level}") {
         val name = call.parameters.getOrFail("name")
         val level = call.parameters.getOrFail("level")
         manager.set(name, level).fold(
            { call.respond(HttpStatusCode.OK) },
            // The only realistic failure is an unparseable level string — that's user input,
            // so 400 BadRequest is more accurate than 500 InternalServerError and won't
            // trigger 5xx alerts on a typo'd curl.
            { call.respondText(it.message ?: "Bad request", ContentType.Text.Plain, HttpStatusCode.BadRequest) },
         )
      }
   }

   if (config.jvmInfo) {
      get("${config.endpointPrefix}/jvm") {
         getJvmDetails().fold(
            { call.respondText(it.toJson(), ContentType.Application.Json, HttpStatusCode.OK) },
            { call.respondText(it.stackTraceToString(), ContentType.Text.Plain, HttpStatusCode.InternalServerError) },
         )
      }
   }

   if (config.gc) {
      get("${config.endpointPrefix}/gc") {
         getGcInfo().fold(
            { call.respondText(it.toJson(), ContentType.Application.Json, HttpStatusCode.OK) },
            { call.respondText(it.stackTraceToString(), ContentType.Text.Plain, HttpStatusCode.InternalServerError) },
         )
      }
   }

   if (config.threadDump) {
      get("${config.endpointPrefix}/threaddump") {
         getThreadDump().fold(
            { call.respondText(it, ContentType.Text.Plain, HttpStatusCode.OK) },
            { call.respondText(it.stackTraceToString(), ContentType.Text.Plain, HttpStatusCode.InternalServerError) },
         )
      }
   }

   if (config.sysprops) {
      get("${config.endpointPrefix}/sysprops") {
         getSysProps().fold(
            { call.respondText(it.toJson(), ContentType.Application.Json, HttpStatusCode.OK) },
            { call.respondText(it.stackTraceToString(), ContentType.Text.Plain, HttpStatusCode.InternalServerError) },
         )
      }
   }

   if (config.operatingSystem) {
      get("${config.endpointPrefix}/os") {
         getOperatingSystem().fold(
            { call.respondText(it.toJson(), ContentType.Application.Json, HttpStatusCode.OK) },
            { call.respondText(it.stackTraceToString(), ContentType.Text.Plain, HttpStatusCode.InternalServerError) },
         )
      }
   }

   config.healthchecks.forEach { (endpoint, registry) ->
      get(endpoint) {
         val status = registry.status()

         val httpStatusCode = when (status.healthy) {
            true -> HttpStatusCode.OK
            false -> HttpStatusCode.ServiceUnavailable
         }

         // Pair payload and content-type so the non-verbose branch (which writes a plain
         // status reason phrase like "OK" / "Service Unavailable") doesn't claim
         // Content-Type: application/json — that broke any client that tried to parse the
         // body as JSON.
         val (resultPayload, contentType) = when (config.verboseHealthCheckResponse) {
            true -> status.healthchecks.map {
               ResultJson(
                  name = it.key,
                  status = it.value.result.status,
                  lastCheck = it.value.timestamp.atOffset(ZoneOffset.UTC).toString(),
                  message = it.value.result.message,
                  cause = it.value.result.cause?.stackTraceToString(),
                  consecutiveSuccesses = it.value.consecutiveSuccesses,
                  consecutiveFailures = it.value.consecutiveFailures,
               )
            }.toJson() to ContentType.Application.Json
            false -> httpStatusCode.description to ContentType.Text.Plain
         }

         call.respondText(resultPayload, contentType, httpStatusCode)
      }
   }
}
