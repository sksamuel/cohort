plugins {
   id("kotlin-conventions")
   id("publishing-conventions")
}

dependencies {
   implementation(projects.cohortApi)
   implementation(libs.r2dbc.spi)
   implementation(libs.r2dbc.pool)
   implementation(libs.kotlinx.coroutines.reactive)
   testImplementation(libs.r2dbc.h2)
   testImplementation(libs.log4j2.slf4j2.impl)
}
