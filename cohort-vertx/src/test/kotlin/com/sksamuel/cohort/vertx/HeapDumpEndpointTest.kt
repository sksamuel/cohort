package com.sksamuel.cohort.vertx

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.vertx.core.Vertx
import io.vertx.ext.web.Router
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.stream.Collectors

private val HPROF_HEADER = "JAVA PROFILE 1.0.2".toByteArray(Charsets.US_ASCII)

private fun tmpHeapDumps(): Set<Path> =
   Files.list(Paths.get(System.getProperty("java.io.tmpdir"))).use { files ->
      files.filter {
         val name = it.fileName.toString()
         name.startsWith("heapdump-") && name.endsWith(".hprof")
      }.collect(Collectors.toSet())
   }

class HeapDumpEndpointTest : FunSpec({

   timeout = 120_000

   val vertx = Vertx.vertx()
   val router = Router.router(vertx)
   router.cohort(initializeCohort { heapDump = true })
   val server = vertx.createHttpServer().requestHandler(router).listen(0).toCompletionStage().toCompletableFuture().get()
   val port = server.actualPort()

   afterSpec {
      vertx.close().toCompletionStage().toCompletableFuture().get()
   }

   fun get(path: String): HttpURLConnection =
      (URL("http://localhost:$port$path").openConnection() as HttpURLConnection).apply {
         connectTimeout = 10_000
         readTimeout = 120_000
      }

   test("heap dump endpoint streams a complete hprof file and deletes it afterwards") {
      val before = tmpHeapDumps()
      val connection = get("/cohort/heapdump")
      connection.responseCode shouldBe 200
      connection.contentType shouldBe "application/octet-stream"
      val (header, length) = connection.inputStream.use { input ->
         val header = input.readNBytes(HPROF_HEADER.size)
         header to header.size + input.transferTo(OutputStream.nullOutputStream())
      }
      header.contentEquals(HPROF_HEADER) shouldBe true
      // Content-Length is the size of the file writeHeapDump wrote, so this checks the whole
      // file was sent.
      connection.contentLengthLong shouldBe length
      // The file is deleted in sendFile's completion handler, which can run just after the
      // client has read the last byte.
      val deadline = System.currentTimeMillis() + 10_000
      while ((tmpHeapDumps() - before).isNotEmpty() && System.currentTimeMillis() < deadline) Thread.sleep(50)
      (tmpHeapDumps() - before) shouldBe emptySet()
   }

   test("heap dump endpoint accepts live=false") {
      val connection = get("/cohort/heapdump?live=false")
      connection.responseCode shouldBe 200
      val (header, length) = connection.inputStream.use { input ->
         val header = input.readNBytes(HPROF_HEADER.size)
         header to header.size + input.transferTo(OutputStream.nullOutputStream())
      }
      header.contentEquals(HPROF_HEADER) shouldBe true
      connection.contentLengthLong shouldBe length
   }

   test("heap dump endpoint rejects an invalid live parameter") {
      get("/cohort/heapdump?live=maybe").responseCode shouldBe 400
   }
})
