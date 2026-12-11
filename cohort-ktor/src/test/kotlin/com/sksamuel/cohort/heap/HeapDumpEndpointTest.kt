package com.sksamuel.cohort.heap

import com.sksamuel.cohort.endpoints.cohort
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.ktor.client.HttpClient
import io.ktor.client.engine.apache5.Apache5
import io.ktor.client.request.get
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.routing.routing
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.stream.Collectors
import kotlin.io.path.name

private val HPROF_HEADER = "JAVA PROFILE 1.0.2".toByteArray(Charsets.US_ASCII)

/** Reads the body without buffering it, returning its first bytes and total length. */
private suspend fun HttpResponse.readHeaderAndLength(): Pair<ByteArray, Long> {
   val channel = bodyAsChannel()
   val buffer = ByteArray(64 * 1024)
   var header = ByteArray(0)
   var total = 0L
   while (true) {
      val n = channel.readAvailable(buffer, 0, buffer.size)
      if (n == -1) break
      if (header.size < HPROF_HEADER.size) {
         header += buffer.copyOfRange(0, minOf(n, HPROF_HEADER.size - header.size))
      }
      total += n
   }
   return header to total
}

private fun tmpHeapDumps(): Set<Path> =
   Files.list(Paths.get(System.getProperty("java.io.tmpdir"))).use { files ->
      files.filter { it.name.startsWith("heapdump-") && it.name.endsWith(".hprof") }.collect(Collectors.toSet())
   }

class HeapDumpEndpointTest : FunSpec() {
   init {

      val server = embeddedServer(Netty, port = 0) {
         routing {
            cohort {
               heapDump = true
            }
         }
      }
      server.start(false)
      val port = runBlocking { server.engine.resolvedConnectors().first().port }

      val client = HttpClient(Apache5) { expectSuccess = false }

      afterSpec {
         client.close()
         server.stop()
      }

      test("heap dump endpoint streams a complete hprof file and deletes it afterwards") {
         val before = tmpHeapDumps()
         client.prepareGet("http://localhost:$port/cohort/heapdump").execute { response ->
            response.status shouldBe HttpStatusCode.OK
            response.contentType()?.withoutParameters() shouldBe ContentType.Application.OctetStream
            val (header, length) = response.readHeaderAndLength()
            header.contentEquals(HPROF_HEADER) shouldBe true
            // Content-Length is the size of the file writeHeapDump wrote (LocalPathContent uses
            // Files.size), so this checks the whole file was sent.
            response.headers[HttpHeaders.ContentLength]?.toLong() shouldBe length
         }
         (tmpHeapDumps() - before) shouldBe emptySet()
      }

      test("heap dump endpoint accepts live=false") {
         client.prepareGet("http://localhost:$port/cohort/heapdump?live=false").execute { response ->
            response.status shouldBe HttpStatusCode.OK
            val (header, length) = response.readHeaderAndLength()
            header.contentEquals(HPROF_HEADER) shouldBe true
            response.headers[HttpHeaders.ContentLength]?.toLong() shouldBe length
         }
      }

      test("heap dump endpoint rejects an invalid live parameter") {
         client.get("http://localhost:$port/cohort/heapdump?live=maybe").status shouldBe HttpStatusCode.BadRequest
      }
   }
}
