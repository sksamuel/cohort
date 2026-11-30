package com.sksamuel.cohort.heap

import com.sksamuel.tabby.results.catching
import com.sun.management.HotSpotDiagnosticMXBean
import java.lang.management.ManagementFactory
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.UUID
import kotlin.io.path.deleteIfExists

private const val HOTSPOT_BEAN_NAME = "com.sun.management:type=HotSpotDiagnostic"

/**
 * Writes a heap dump in hprof format to a new file in `java.io.tmpdir` and returns its path.
 *
 * The dump is not loaded into memory, so this is safe to call when the heap is nearly full
 * and for dumps larger than 2 GB. Stream the file to its destination instead of reading it.
 *
 * The caller owns the returned file and must delete it when finished.
 *
 * @param live if true (the default), only objects reachable from GC roots are dumped, which
 *             forces a full GC first. If false, all objects in the heap are dumped, including
 *             unreachable ones, and no GC is forced.
 */
fun writeHeapDump(live: Boolean = true): Result<Path> = writeHeapDump(live) { path, l ->
   val server = ManagementFactory.getPlatformMBeanServer()
   val mxBean = ManagementFactory.newPlatformMXBeanProxy(server, HOTSPOT_BEAN_NAME, HotSpotDiagnosticMXBean::class.java)
   mxBean.dumpHeap(path, l)
}

/**
 * [writeHeapDump] with the dump call injected, so tests can make it fail.
 *
 * Uses tabby's [catching] rather than [runCatching]: only non-fatal errors become a
 * [Result.failure]. Fatal errors (OutOfMemoryError and other VirtualMachineErrors, LinkageError,
 * InterruptedException, CancellationException) are rethrown. This endpoint is most often called
 * when the heap is nearly full, and turning an OutOfMemoryError into a value would let the
 * caller carry on (and allocate a stack trace string) in a JVM that is already failing.
 */
internal fun writeHeapDump(live: Boolean, dumpHeap: (path: String, live: Boolean) -> Unit): Result<Path> = catching {
   val tmpDir = Paths.get(System.getProperty("java.io.tmpdir"))
   // dumpHeap throws if the target already exists, so use a UUID rather than currentTimeMillis
   // (two calls in the same millisecond would otherwise collide).
   val path = tmpDir.resolve("heapdump-${UUID.randomUUID()}.hprof")
   // If dumpHeap partially writes the file and then throws (disk full, IOException, JMX issue)
   // the temp file would otherwise be left behind on every failed call. This rethrows, so it
   // deletes the file for fatal errors too without swallowing them.
   try {
      dumpHeap(path.toString(), live)
   } catch (t: Throwable) {
      path.deleteIfExists()
      throw t
   }
   path
}

/**
 * Returns a heap dump of live objects in hprof format.
 *
 * This reads the whole dump into a byte array on the heap being dumped. A dump is roughly the
 * size of the live heap, so this throws [OutOfMemoryError] unless at least that much heap is
 * free, and it cannot return a dump larger than 2 GB.
 */
@Deprecated(
   "Loads the whole heap dump into memory, which throws OutOfMemoryError when the heap is nearly full. " +
      "Use writeHeapDump() and stream the file instead.",
   ReplaceWith("writeHeapDump()", "com.sksamuel.cohort.heap.writeHeapDump"),
)
fun getHeapDump(): Result<ByteArray> = runCatching {
   // runCatching, not writeHeapDump's non-fatal catching: this function has always returned
   // every error, including OutOfMemoryError, as a failure, and its behaviour is kept as is.
   val path = writeHeapDump(live = true).getOrThrow()
   try {
      Files.readAllBytes(path)
   } finally {
      path.deleteIfExists()
   }
}
