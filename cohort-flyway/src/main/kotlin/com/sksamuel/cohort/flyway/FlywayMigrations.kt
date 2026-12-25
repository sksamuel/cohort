package com.sksamuel.cohort.flyway

import com.sksamuel.cohort.db.DatabaseMigrationManager
import com.sksamuel.cohort.db.Migration
import com.sksamuel.tabby.results.catching
import org.flywaydb.core.Flyway
import java.time.Instant
import javax.sql.DataSource

class FlywayMigrations(private val ds: DataSource) : DatabaseMigrationManager {

  override fun migrations() = catching {
    Flyway
      .configure()
      .dataSource(ds)
      .load()
      .info()
      .all()
      .map {
        Migration(
          script = it.script,
          description = it.description,
          checksum = it.checksum?.toString() ?: "",
          author = it.installedBy ?: "",
          timestamp = it.installedOn?.toInstant() ?: Instant.ofEpochMilli(0),
          version = it.version?.toString() ?: "",
          state = it.state.displayName,
        )
      }
  }

}
