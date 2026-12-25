package com.sksamuel.cohort.elastic

import co.elastic.clients.elasticsearch.ElasticsearchClient
import co.elastic.clients.elasticsearch.core.CountRequest
import co.elastic.clients.elasticsearch._types.ElasticsearchException
import com.sksamuel.cohort.HealthCheck
import com.sksamuel.cohort.HealthCheckResult
import com.sksamuel.tabby.results.catching
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible

/**
 * A cohort [HealthCheck] which checks that an elastic index exists, and optionally, that it is not empty.
 *
 * @param client the high level rest client to use to connect.
 * @param index the index name to check for.
 * @param failIfEmpty if true, the health check will fail if the elastic index is empty.
 */
class ElasticIndexHealthCheck(
   private val client: ElasticsearchClient,
   private val index: String,
   private val failIfEmpty: Boolean = false,
   override val name: String = "elastic_index",
) : HealthCheck {

   override suspend fun check(): HealthCheckResult {
      return catching {
         runInterruptible(Dispatchers.IO) {
            val count = client.count(CountRequest.Builder().index(index).build())
            if (count.count() == 0L && failIfEmpty) {
               HealthCheckResult.unhealthy("Elastic index '$index' is empty")
            } else {
               HealthCheckResult.healthy("Detected elastic index '$index'")
            }
         }
      }.getOrElse {
         // Detect index-not-found via the typed ErrorCause when possible. The previous code
         // matched the literal substring "index_not_found_exception" on the formatted message,
         // which differs across client versions and wrappers — a genuine missing-index
         // condition could end up reported as "Error connecting to elastic cluster".
         val esException = it as? ElasticsearchException
            ?: it.cause as? ElasticsearchException
         val errorType = esException?.error()?.type()
         val isIndexNotFound = errorType == "index_not_found_exception"
            || it.message?.contains("index_not_found_exception") == true
         if (isIndexNotFound) {
            HealthCheckResult.unhealthy("Elastic index '$index' was not found", it)
         } else {
            HealthCheckResult.unhealthy("Error connecting to elastic cluster", it)
         }
      }
   }
}
