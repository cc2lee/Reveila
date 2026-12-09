import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar

val skipWebUi = (findProperty("skipWebUi") as? String)?.equals("true", ignoreCase = true) == true

plugins {
    id("reveila-project")
    id("org.jetbrains.kotlin.jvm")
    application
    alias(libs.plugins.shadow)
}

group = "com.reveila.server"
version = "1.0.0"
description = "Default lightweight Ktor Server host for Reveila (Zero Spring Boot)"

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(libs.versions.java.server.get()))
    }
}

application {
    mainClass.set("com.reveila.server.ktor.ReveilaKtorServerKt")
}

val aeginWasmDistDir = rootProject.layout.projectDirectory.dir("apps/Aegin/build/dist/wasmJs/productionExecutable")

tasks.named<ProcessResources>("processResources") {
    if (!skipWebUi && findProject(":apps:Aegin") != null) {
        dependsOn(":apps:Aegin:wasmJsBrowserDistribution")
    }
    from(aeginWasmDistDir) {
        into("static")
    }
}

dependencies {
    implementation(project(":server:core"))

    // Ktor Server (Netty + Jackson + CORS + Auth/JWT + StatusPages)
    implementation(libs.ktor.server.core)
    implementation(libs.ktor.server.netty)
    implementation(libs.ktor.server.content.negotiation)
    implementation(libs.ktor.serialization.jackson)
    implementation(libs.ktor.server.cors)
    implementation(libs.ktor.server.status.pages)
    implementation(libs.ktor.server.auth)
    implementation(libs.ktor.server.auth.jwt)
    implementation(libs.java.jwt)
    implementation(libs.jwks.rsa)

    implementation(libs.bundles.slf4j)

    testImplementation(libs.ktor.server.test.host)
    testImplementation(platform(libs.junit.bom))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    testLogging {
        events("passed", "skipped", "failed")
    }
}

tasks.withType<ShadowJar>().configureEach {
    archiveFileName.set("reveila-server-ktor.jar")
    destinationDirectory.set(file("${project.rootDir}/system-home/standard/libs"))
    mergeServiceFiles()
}
