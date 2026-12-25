package com.sksamuel.cohort.logback

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.LoggerContext
import com.sksamuel.cohort.logging.LogManager
import com.sksamuel.cohort.logging.Logger
import com.sksamuel.tabby.results.catching
import org.slf4j.LoggerFactory

object LogbackManager : LogManager {

  override fun levels() =
    listOf(Level.DEBUG, Level.TRACE, Level.INFO, Level.ERROR, Level.OFF, Level.WARN).map { it.levelStr }

  override fun loggers(): List<Logger> {
    val context = LoggerFactory.getILoggerFactory() as LoggerContext
    return context.loggerList.map {
      Logger(
        name = it.name,
        level = it.level?.levelStr ?: it.effectiveLevel.levelStr,
      )
    }
  }

  override fun set(name: String, level: String) = catching {
    val context = LoggerFactory.getILoggerFactory() as LoggerContext
    val logger = context.getLogger(name)
    // Level.toLevel(String) defaults to DEBUG on unknown input, which silently lowers the
    // log level instead of reporting an error. Use the explicit two-arg variant with a null
    // default and fail loudly if the level can't be parsed.
    logger.level = Level.toLevel(level, null) ?: error("Unknown log level: $level")
  }
}
