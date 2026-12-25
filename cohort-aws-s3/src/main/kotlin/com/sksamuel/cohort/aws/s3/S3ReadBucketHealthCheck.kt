package com.sksamuel.cohort.aws.s3

import com.amazonaws.services.s3.AmazonS3
import com.amazonaws.services.s3.AmazonS3Client
import com.amazonaws.services.s3.model.HeadBucketRequest
import com.amazonaws.services.s3.model.HeadBucketResult
import com.sksamuel.cohort.HealthCheck
import com.sksamuel.cohort.HealthCheckResult
import com.sksamuel.tabby.results.catching
import com.sksamuel.tabby.results.flatMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible

/**
 * A Cohort [HealthCheck] that checks for connectivity and read permissions to an S3 bucket.
 */
class S3ReadBucketHealthCheck(
   private val bucketName: String,
   val createClient: () -> AmazonS3 = { AmazonS3Client.builder().build() },
   override val name: String = "aws_s3_bucket",
) : HealthCheck {

   private suspend fun use(client: AmazonS3): Result<HeadBucketResult> {
      // `.also { client.shutdown() }` does not run if the inner runInterruptible block
      // is cancelled (it throws CancellationException before returning a value). Use
      // try/finally to guarantee the client is closed even on cancellation.
      return try {
         runInterruptible(Dispatchers.IO) {
            catching {
               client.headBucket(HeadBucketRequest(bucketName))
            }
         }
      } finally {
         catching { client.shutdown() }
      }
   }

   override suspend fun check(): HealthCheckResult {
      return catching { createClient() }
         .flatMap { use(it) }
         .fold(
            { HealthCheckResult.healthy("Connected to bucket $bucketName") },
            { HealthCheckResult.unhealthy("Could not connect to bucket $bucketName", it) }
         )
   }
}
