rootProject.name = "cohort"

include(
   "cohort-api",
   "cohort-aws-dynamo",
   "cohort-aws-s3",
   "cohort-aws-sqs",
   "cohort-aws-sns",
   "cohort-azure",
   "cohort-cassandra",
   "cohort-clickhouse",
   "cohort-dbcp",
   "cohort-elastic",
   "cohort-flyway",
   "cohort-gcp",
   "cohort-hikari",
   "cohort-jedis",
   "cohort-kafka",
   "cohort-ktor",
   "cohort-lettuce",
   "cohort-liquibase",
   "cohort-log4j2",
   "cohort-logback",
   "cohort-micrometer",
   "cohort-mongo",
   "cohort-pulsar",
   "cohort-r2dbc",
   "cohort-rabbit",
   "cohort-vertx",
)

enableFeaturePreview("STABLE_CONFIGURATION_CACHE")
enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

plugins { id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0" }

dependencyResolutionManagement {
   repositories {
      mavenLocal()
      mavenCentral()
   }
   versionCatalogs {
      create("libs") {

         val micrometer = "1.17.2"
         library("micrometer-core", "io.micrometer:micrometer-core:$micrometer")

         val hikari = "7.1.0"
         library("hikari", "com.zaxxer:HikariCP:$hikari")

         library("r2dbc-spi", "io.r2dbc:r2dbc-spi:1.0.0.RELEASE")
         library("r2dbc-pool", "io.r2dbc:r2dbc-pool:1.0.3.RELEASE")
         library("r2dbc-h2", "io.r2dbc:r2dbc-h2:1.1.0.RELEASE")
         library("kotlinx-coroutines-reactive", "org.jetbrains.kotlinx:kotlinx-coroutines-reactive:1.11.0")

         val flyway = "13.13.0"
         library("flyway-core", "org.flywaydb:flyway-core:$flyway")

         val kafka = "4.3.1"
         library("kafka-client", "org.apache.kafka:kafka-clients:$kafka")

         val lettuce = "7.6.0.RELEASE"
         library("lettuce-core", "io.lettuce:lettuce-core:$lettuce")

         val liquibase = "5.0.4"
         library("liquibase-core", "org.liquibase:liquibase-core:$liquibase")

         val jedis = "8.0.2"
         library("jedis", "redis.clients:jedis:$jedis")

         library("rabbitmq", "com.rabbitmq:amqp-client:5.39.0")
         library("dbcp2", "org.apache.commons:commons-dbcp2:2.14.0")
         library("pulsar-client", "org.apache.pulsar:pulsar-client:4.2.5")

         val mongo = "5.17.0"
         library("mongodb-driver-sync", "org.mongodb:mongodb-driver-sync:$mongo")
         library("mongodb-driver-coroutine", "org.mongodb:mongodb-driver-kotlin-coroutine:$mongo")

         library(
            "elasticsearch-rest-high-level-client",
            "org.elasticsearch.client:elasticsearch-rest-high-level-client:7.17.29"
         )

         library("elasticsearch-java", "co.elastic.clients:elasticsearch-java:8.19.26")

         val awssdk = "1.12.797"
         library("aws-java-sdk-dynamodb", "com.amazonaws:aws-java-sdk-dynamodb:$awssdk")
         library("aws-java-sdk-s3", "com.amazonaws:aws-java-sdk-s3:$awssdk")
         library("aws-java-sdk-sns", "com.amazonaws:aws-java-sdk-sns:$awssdk")
         library("aws-java-sdk-sqs", "com.amazonaws:aws-java-sdk-sqs:$awssdk")

         library("azure-storage-blob", "com.azure:azure-storage-blob:12.37.2")

         library("google-cloud-storage", "com.google.cloud:google-cloud-storage:2.82.0")

         library("clickhouse-client", "com.clickhouse:client-v2:0.11.3")

         val log4j2 = "2.26.1"
         library("log4j2-api", "org.apache.logging.log4j:log4j-api:$log4j2")
         library("log4j2-core", "org.apache.logging.log4j:log4j-core:$log4j2")
         library("log4j2-slf4j2-impl", "org.apache.logging.log4j:log4j-slf4j2-impl:$log4j2")

         val ktor = "3.6.1"
         library("ktor-client-apache5", "io.ktor:ktor-client-apache5:$ktor")
         library("ktor-server-host-common", "io.ktor:ktor-server-host-common:$ktor")
         library("ktor-server-netty", "io.ktor:ktor-server-netty:$ktor")
         library("ktor-server-test-host", "io.ktor:ktor-server-test-host:$ktor")

         val logback = "1.6.6"
         library("logback-classic", "ch.qos.logback:logback-classic:$logback")
         library("logback-core", "ch.qos.logback:logback-core:$logback")

         val jackson = "2.23.0"
         library("jackson-core", "com.fasterxml.jackson.core:jackson-core:$jackson")
         library("jackson-datatype-jsr310","com.fasterxml.jackson.datatype:jackson-datatype-jsr310:$jackson")
         library("jackson-module-kotlin", "com.fasterxml.jackson.module:jackson-module-kotlin:$jackson")

         val testContainers = "2.0.5"
         library("testcontainers", "org.testcontainers:testcontainers:$testContainers")
         library("testcontainers-postgresql", "org.testcontainers:testcontainers-postgresql:$testContainers")
         library("testcontainers-rabbitmq", "org.testcontainers:testcontainers-rabbitmq:$testContainers")
         library("testcontainers-elasticsearch", "org.testcontainers:testcontainers-elasticsearch:$testContainers")
         library("testcontainers-mongodb", "org.testcontainers:testcontainers-mongodb:$testContainers")
         library("testcontainers-kafka", "org.testcontainers:testcontainers-kafka:$testContainers")
         library("testcontainers-cassandra", "org.testcontainers:testcontainers-cassandra:$testContainers")

         val vertx = "5.2.3"
         library("vertx-core", "io.vertx:vertx-core:$vertx")
         library("vertx-web", "io.vertx:vertx-web:$vertx")
         library("vertx-kotlin", "io.vertx:vertx-lang-kotlin:$vertx")
         library("vertx-coroutines", "io.vertx:vertx-lang-kotlin-coroutines:$vertx")
         library("vertx-micrometer", "io.vertx:vertx-micrometer-metrics:$vertx")

         val cassandra = "4.19.4"
         library("cassandra", "org.apache.cassandra:java-driver-core:$cassandra")

         val mockk = "1.14.13"
         library("mockk", "io.mockk:mockk:$mockk")
      }
   }
}

