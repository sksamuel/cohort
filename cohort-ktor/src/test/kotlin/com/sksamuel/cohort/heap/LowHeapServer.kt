package com.sksamuel.cohort.heap

import com.sksamuel.cohort.endpoints.cohort
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import kotlinx.coroutines.runBlocking

/**
 * Started in a forked JVM by [HeapDumpLowMemoryTest] with a small -Xmx.
 *
 * Holds a live set larger than the heap that is left free, so a heap dump is bigger than the
 * free heap. Serves the real cohort endpoint at /cohort/heapdump, and at /legacy/heapdump the
 * old implementation that loads the dump into a ByteArray, to show the test can tell them apart.
 *
 * Prints "PORT=<port>" once listening.
 */
object LowHeapServer {

   // Kept reachable for the lifetime of the process so it is part of every live dump.
   @Volatile
   private var ballast: List<ByteArray> = emptyList()

   @JvmStatic
   fun main(args: Array<String>) {
      val ballastMb = args[0].toInt()
      // 64 KB chunks: 1 MB arrays would be G1 humongous objects and use twice the heap.
      ballast = List(ballastMb * 16) { ByteArray(64 * 1024) { 1 } }

      val server = embeddedServer(Netty, port = 0) {
         routing {
            cohort {
               heapDump = true
            }
            get("/legacy/heapdump") {
               @Suppress("DEPRECATION")
               getHeapDump().fold(
                  { call.respondBytes(it, ContentType.Application.OctetStream, HttpStatusCode.OK) },
                  { call.respondText(it.toString(), ContentType.Text.Plain, HttpStatusCode.InternalServerError) },
               )
            }
         }
      }
      server.start(false)
      val port = runBlocking { server.engine.resolvedConnectors().first().port }
      println("PORT=$port")
      System.out.flush()
      Thread.currentThread().join()
   }
}
