package com.sksamuel.cohort.vertx

import com.sksamuel.cohort.endpoints.CohortConfiguration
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
import io.netty.handler.codec.http.HttpResponseStatus
import io.vertx.ext.web.Router
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.time.ZoneOffset
import kotlin.io.path.deleteIfExists

fun initializeCohort(configure: CohortConfiguration.() -> Unit = {}): CohortConfiguration {
   return CohortConfiguration().also(configure)
}

fun Router.cohort(cohort: CohortConfiguration) {

   val router = this
   val logger = LoggerFactory.getLogger(Router::class.java)

   if (cohort.heapDump) {
      router.get("${cohort.endpointPrefix}/heapdump")
         .handler { context ->
            // ?live=false skips the forced full GC and dumps unreachable objects too.
            val liveParam = context.queryParams().get("live")
            val live = if (liveParam == null) true else liveParam.toBooleanStrictOrNull()
            if (live == null) {
               context.response().setStatusCode(400).end()
               return@handler
            }
            // Stream the dump from disk. Reading it into a Buffer needs as much free heap as
            // the dump itself, so it threw OutOfMemoryError exactly when a dump is most wanted.
            writeHeapDump(live).fold(
               { path ->
                  // Open the channel ourselves so Vert.x does not close it: we close it, then
                  // delete the file, once the response has been written or has failed.
                  // Only IOException is handled in this block. Fatal errors such as
                  // OutOfMemoryError must propagate, not become a 500 or be swallowed.
                  val channel = try {
                     FileChannel.open(path, StandardOpenOption.READ)
                  } catch (e: IOException) {
                     try {
                        path.deleteIfExists()
                     } catch (d: IOException) {
                        e.addSuppressed(d)
                     }
                     logger.warn("Could not open heap dump file $path", e)
                     context.response().setStatusCode(500).end()
                     return@fold
                  }
                  val cleanup = {
                     try {
                        channel.close()
                     } catch (e: IOException) {
                        logger.warn("Could not close heap dump file $path", e)
                     }
                     try {
                        path.deleteIfExists()
                     } catch (e: IOException) {
                        logger.warn("Could not delete heap dump file $path", e)
                     }
                  }
                  try {
                     context.response()
                        .putHeader("Content-Type", "application/octet-stream")
                        .sendFile(channel)
                        .onComplete { cleanup() }
                  } catch (t: Throwable) {
                     cleanup()
                     throw t
                  }
               },
               { context.response().setStatusCode(500).end() },
            )
         }
   }

   if (cohort.memory) {
      router.get("${cohort.endpointPrefix}/memory")
         .handler { context ->
            getMemoryInfo().fold(
               { context.json(it) },
               { context.response().setStatusCode(500).end() },
            )
         }
   }

   cohort.dataSources.let { dsm ->
      if (dsm.isNotEmpty()) {
         router.get("${cohort.endpointPrefix}/datasources")
            .handler { context ->
               dsm.map { it.info() }.sequence().fold(
                  { context.json(it) },
                  { context.response().setStatusCode(500).end() },
               )
            }
      }
   }

   cohort.migrations?.let { m ->
      router.get("${cohort.endpointPrefix}/dbmigration")
         .handler { context ->
            m.migrations().fold(
               { context.json(it) },
               { context.response().setStatusCode(500).end() },
            )
         }
   }

   cohort.logManager?.let { manager ->

      router.get("${cohort.endpointPrefix}/logging")
         .handler { context ->
            catching {
               val levels = manager.levels()
               val loggers = manager.loggers()
               LogInfo(levels, loggers)
            }.fold(
               { context.json(it) },
               { context.response().setStatusCode(500).end() },
            )
         }

      router.put("${cohort.endpointPrefix}/logging/{name}/{level}")
         .handler { context ->
            val name = context.pathParam("name")
            val level = context.pathParam("level")
            if (name == null || level == null) {
               context.response().setStatusCode(400).end()
               return@handler
            }
            manager.set(name, level).fold(
               // The success value is Unit; serializing it as JSON produces a nonsensical body.
               // Mirror the Ktor endpoint, which returns an empty 200 OK on success.
               { context.response().setStatusCode(200).end() },
               { context.response().setStatusCode(500).end() },
            )
         }
   }

   if (cohort.jvmInfo) {
      router.get("${cohort.endpointPrefix}/jvm")
         .handler { context ->
            getJvmDetails().fold(
               { context.json(it) },
               { context.response().setStatusCode(500).end() },
            )
         }
   }

   if (cohort.gc) {
      router.get("${cohort.endpointPrefix}/gc")
         .handler { context ->
            getGcInfo().fold(
               { context.json(it) },
               { context.response().setStatusCode(500).end() },
            )
         }
   }

   if (cohort.threadDump) {
      val endpoint = "${cohort.endpointPrefix}/threaddump"
      logger.debug("Deploying threadDump endpoint at $endpoint")
      router.get(endpoint)
         .handler { context ->
            getThreadDump().fold(
               { context.response().end(it) },
               { context.response().setStatusCode(500).end() },
            )
         }
   }

   if (cohort.sysprops) {
      val endpoint = "${cohort.endpointPrefix}/sysprops"
      logger.debug("Deploying sysprops endpoint at $endpoint")
      router.get(endpoint)
         .handler { context ->
            getSysProps().fold(
               { context.json(it) },
               { context.response().setStatusCode(500).end() },
            )
         }
   }

   if (cohort.operatingSystem) {
      val endpoint = "${cohort.endpointPrefix}/os"
      logger.debug("Deploying operatingSystem endpoint at $endpoint")
      router.get(endpoint)
         .handler { context ->
            getOperatingSystem().fold(
               { context.json(it) },
               { context.response().setStatusCode(500).end() },
            )
         }
   }

   cohort.healthchecks.forEach { (endpoint, registry) ->
      logger.debug("Deploying healthcheck at $endpoint")

      router.get(endpoint)
         .handler { context ->

            val status = registry.status()
            val httpStatus = if (status.healthy) HttpResponseStatus.OK else HttpResponseStatus.SERVICE_UNAVAILABLE
            context.response().setStatusCode(httpStatus.code())

            if (cohort.verboseHealthCheckResponse) {
               val results = status.healthchecks.map {
                  ResultJson(
                     name = it.key,
                     status = it.value.result.status,
                     lastCheck = it.value.timestamp.atOffset(ZoneOffset.UTC).toString(),
                     message = it.value.result.message,
                     cause = it.value.result.cause?.stackTraceToString(),
                     consecutiveSuccesses = it.value.consecutiveSuccesses,
                     consecutiveFailures = it.value.consecutiveFailures,
                  )
               }
               context.json(results)
            } else {
               // Set an explicit Content-Type — without one, Vert.x emits no header at all,
               // which trips proxies and clients that sniff. Mirrors the Ktor sibling fix.
               context.response()
                  .putHeader("Content-Type", "text/plain")
                  .end(httpStatus.reasonPhrase())
            }
         }
   }
}
