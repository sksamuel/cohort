package com.sksamuel.cohort.heap

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.longs.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Paths
import java.util.concurrent.TimeUnit

private const val XMX_MB = 192

// Live set well over half the heap, so the dump is larger than the heap left free.
private const val BALLAST_MB = 120

/**
 * Regression test for the heap dump endpoint loading the whole dump into the heap.
 *
 * Forks a JVM with -Xmx${XMX_MB}m holding ${BALLAST_MB} MB of live data and
 * -XX:+ExitOnOutOfMemoryError (common in containers). A dump of that process is over
 * ${BALLAST_MB} MB, more than the free heap, so reading it into a ByteArray must fail.
 */
class HeapDumpLowMemoryTest : FunSpec({

   fun startServer(): Pair<Process, Int> {
      val java = Paths.get(System.getProperty("java.home"), "bin", "java").toString()
      val process = ProcessBuilder(
         java,
         "-Xmx${XMX_MB}m",
         "-XX:+ExitOnOutOfMemoryError",
         "-cp",
         System.getProperty("java.class.path"),
         LowHeapServer::class.java.name,
         BALLAST_MB.toString(),
      ).redirectErrorStream(true).start()

      val reader = BufferedReader(InputStreamReader(process.inputStream))
      var port: Int? = null
      while (port == null) {
         val line = reader.readLine() ?: error("Forked server exited before listening (exit ${process.waitFor()})")
         if (line.startsWith("PORT=")) port = line.removePrefix("PORT=").toInt()
      }
      // Keep draining output so the child never blocks on a full pipe.
      Thread { reader.useLines { lines -> lines.forEach { println("[forked] $it") } } }
         .apply { isDaemon = true }
         .start()
      return process to port
   }

   /** Returns the status code, the first bytes of the body and the body length, without buffering the body. */
   fun get(port: Int, path: String): Triple<Int, ByteArray, Long> {
      val connection = (URL("http://localhost:$port$path").openConnection() as HttpURLConnection).apply {
         connectTimeout = 10_000
         readTimeout = 120_000
      }
      val status = connection.responseCode
      if (status != 200) return Triple(status, ByteArray(0), 0L)
      return connection.inputStream.use { input ->
         val header = input.readNBytes(18)
         Triple(status, header, header.size + input.transferTo(OutputStream.nullOutputStream()))
      }
   }

   test("heap dump endpoint returns a dump larger than the free heap") {
      val (process, port) = startServer()
      try {
         val (status, header, length) = get(port, "/cohort/heapdump")
         status shouldBe 200
         String(header, Charsets.US_ASCII) shouldBe "JAVA PROFILE 1.0.2"
         length shouldBeGreaterThan BALLAST_MB * 1024L * 1024L
         process.isAlive shouldBe true
      } finally {
         process.destroyForcibly().waitFor(30, TimeUnit.SECONDS)
      }
   }

   test("control: loading the dump into a ByteArray kills the same server") {
      val (process, port) = startServer()
      try {
         // Either the connection drops when the process exits (an IOException), or (if the JVM
         // survived) it is not a 200. ExitOnOutOfMemoryError makes the first the expected outcome.
         val status = try {
            get(port, "/legacy/heapdump").first
         } catch (e: IOException) {
            null
         }
         status shouldNotBe 200
         process.waitFor(60, TimeUnit.SECONDS) shouldBe true
         process.exitValue() shouldNotBe 0
      } finally {
         process.destroyForcibly().waitFor(30, TimeUnit.SECONDS)
      }
   }
})
