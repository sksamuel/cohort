package com.sksamuel.cohort.heap

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.longs.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.deleteIfExists
import kotlin.io.path.exists
import kotlin.io.path.fileSize

private val HPROF_HEADER = "JAVA PROFILE 1.0.2".toByteArray(Charsets.US_ASCII)

private fun ByteArray.startsWithHprofHeader(): Boolean =
   size >= HPROF_HEADER.size && copyOfRange(0, HPROF_HEADER.size).contentEquals(HPROF_HEADER)

class HeapdumpTest : FunSpec({

   val writtenPaths = mutableListOf<Path>()

   test("writeHeapDump writes an hprof file and leaves it for the caller") {
      val path = writeHeapDump().getOrThrow()
      try {
         path.exists() shouldBe true
         path.fileSize() shouldBeGreaterThan 0L
         Files.newInputStream(path).use { it.readNBytes(HPROF_HEADER.size) }.startsWithHprofHeader() shouldBe true
      } finally {
         path.deleteIfExists()
      }
   }

   test("writeHeapDump(live = false) writes an hprof file") {
      val path = writeHeapDump(live = false).getOrThrow()
      try {
         Files.newInputStream(path).use { it.readNBytes(HPROF_HEADER.size) }.startsWithHprofHeader() shouldBe true
      } finally {
         path.deleteIfExists()
      }
   }

   // Writes a partial file, as a real dumpHeap failing half way would, then throws.
   fun failingDump(error: Throwable): (String, Boolean) -> Unit = { path, _ ->
      Files.write(Paths.get(path), "partial".toByteArray())
      writtenPaths.add(Paths.get(path))
      throw error
   }

   test("writeHeapDump returns a non-fatal dump failure as a Result and deletes the partial file") {
      val result = writeHeapDump(live = true, dumpHeap = failingDump(IOException("disk full")))
      result.exceptionOrNull().shouldBeInstanceOf<IOException>()
      writtenPaths.last().exists() shouldBe false
   }

   test("writeHeapDump rethrows OutOfMemoryError instead of returning it, and deletes the partial file") {
      shouldThrow<OutOfMemoryError> {
         writeHeapDump(live = true, dumpHeap = failingDump(OutOfMemoryError("Java heap space")))
      }
      writtenPaths.last().exists() shouldBe false
   }

   test("writeHeapDump rethrows InterruptedException instead of returning it") {
      shouldThrow<InterruptedException> {
         writeHeapDump(live = true, dumpHeap = failingDump(InterruptedException()))
      }
      writtenPaths.last().exists() shouldBe false
   }

   test("deprecated getHeapDump still returns an hprof byte array") {
      @Suppress("DEPRECATION")
      val bytes = getHeapDump().getOrThrow()
      bytes.startsWithHprofHeader() shouldBe true
   }
})
