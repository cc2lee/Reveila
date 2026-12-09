plugins {
    id("reveila-java")
}

group = "com.reveila.server"
version = "1.0.0"
description = "Spring-free shared JVM server core for Reveila"

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(libs.versions.java.server.get()))
    }
}

dependencies {
    // Pre-built Reveila Core, Extensions, and Guarded Runtime binaries
    api(files("${rootProject.projectDir}/distribution/jvm/reveila-rt.jar"))
    api(files("${rootProject.projectDir}/distribution/jvm/reveila-ext.jar"))
    api(files("${rootProject.projectDir}/distribution/jvm/reveila-core.jar"))

    // Runtime dependencies required by Reveila Core & Ext
    api(libs.kotlin.stdlib)
    api(libs.kotlinx.coroutines.core)
    api(libs.kotlinx.datetime)
    api(libs.kotlinx.serialization.json)
    api(libs.kotlinx.io.core)
    api(libs.okhttp)
    api(libs.commons.compress)
    api(libs.commonmark)
    api(libs.jsoup)
    api(libs.jspecify)
    api(libs.json.schema.validator)
    api(libs.docker.java.api)
    api(libs.docker.java.core)
    api(libs.docker.java.transport.httpclient5)

    // Lightweight persistence & security (ZERO Spring / ZERO Hibernate)
    api(libs.hikaricp)
    api(libs.postgresql)
    runtimeOnly(libs.h2)
    api(libs.jbcrypt)
    api(libs.bundles.jackson)
    api(libs.slf4j.api)

    testImplementation(libs.h2)
}

tasks.named<JavaCompile>("compileJava") {
    dependsOn(":reveila:core:exportJvmJar")
    dependsOn(":reveila:ext:exportExtJar")
    dependsOn(":reveila:rt:exportRtJar")
}
