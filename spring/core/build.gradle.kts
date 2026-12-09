// Optional Enterprise Spring Boot Host Shell for Reveila.
// Selected via `server.host=spring` in reveila.properties when enterprise customers
// require built-in Spring Security (SAML 2.0, Multi-Tenant OIDC, Active Directory / LDAP).
// All shared server logic lives in `:server:core` (100% Spring-free).

val skipWebUi = (findProperty("skipWebUi") as? String)?.equals("true", ignoreCase = true) == true

group = "com.reveila.spring"
version = "1.0.0"
description = "Optional Enterprise Spring Boot Security Shell for Reveila"

plugins {
    id("reveila-spring")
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
    // Shared Spring-free server core (Reveila engine, JDBC, PgVectorStore, LocalModelManager, API handlers)
    implementation(project(":server:core"))

    // Enterprise Security (the primary reason to opt into the Spring Boot shell)
    api("org.springframework.boot:spring-boot-starter-security")
    implementation("org.springframework.boot:spring-boot-starter-oauth2-client")
    implementation("org.springframework.boot:spring-boot-starter-oauth2-resource-server")
    implementation("org.springframework.security:spring-security-saml2-service-provider")
    implementation("org.springframework.security:spring-security-ldap")

    // Web, Actuator, Mail, and Enterprise JPA (for TenantSsoConfig / User / Org)
    implementation("org.springframework.boot:spring-boot-starter-web")
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("org.springframework.boot:spring-boot-starter-mail")
    implementation("org.springframework.boot:spring-boot-starter-data-jpa")

    // Optional AWS S3 Enterprise upload integration
    implementation(platform(libs.aws.sdk.bom))
    implementation(libs.aws.sdk.s3)

    runtimeOnly("com.h2database:h2")
    developmentOnly("org.springframework.boot:spring-boot-devtools")
}

tasks.withType<org.springframework.boot.gradle.tasks.bundling.BootJar> {
    archiveFileName.set("reveila-server-spring.jar")
    destinationDirectory.set(file("${project.rootDir}/system-home/standard/libs"))
}

tasks.withType<org.springframework.boot.gradle.tasks.run.BootRun> {
    jvmArgs = listOf("-Xmx2048m", "-Dspring.profiles.active=dev")
}
