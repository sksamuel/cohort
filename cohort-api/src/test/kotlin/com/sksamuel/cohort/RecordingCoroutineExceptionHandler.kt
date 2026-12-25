package com.sksamuel.cohort

import kotlinx.coroutines.CoroutineExceptionHandler
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * Registered through ServiceLoader in META-INF/services, like a global coroutine exception
 * handler an application would install. Only records what it receives.
 */
class RecordingCoroutineExceptionHandler :
   AbstractCoroutineContextElement(CoroutineExceptionHandler), CoroutineExceptionHandler {

   override fun handleException(context: CoroutineContext, exception: Throwable) {
      received.add(exception)
   }

   companion object {
      val received = ConcurrentLinkedQueue<Throwable>()
   }
}
