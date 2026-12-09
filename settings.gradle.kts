// Reveila-Suite/settings.gradle.kts

pluginManagement {
    repositories {
        google()
        gradlePluginPortal()
        mavenCentral()
    }
}

plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

dependencyResolutionManagement {
    repositories {
        // If a library is available from more than one of the listed repositories,
        // Gradle will simply pick the first one.
        google()
        gradlePluginPortal()
        mavenCentral()
        maven {
            url = uri("https://build.shibboleth.net/maven/releases/")
            content {
                includeGroupByRegex("org\\.opensaml.*")
                includeGroupByRegex("net\\.shibboleth.*")
            }
        }
    }
}

includeBuild("build-logic")

// Multi-Project Rules:
// Every subproject must be included in the root settings.gradle.kts via include("project-name").
// If you moved a project into a sub-folder but didn't update the include path, Gradle will ignore it.
// MUST specify a custom path if you want the project name to differ from its folder name,
// or if the project is located outside the root hierarchy.
// Example 1: include(":my-project"); project(":my-project").projectDir = file("path/to/my-project")
// In a flat structure, if you want the project to be named :reveila but its files are physically inside spring/reveila/,
// Example 2: include("reveila"); project(":reveila").projectDir = file("spring/reveila")

// Multi-Project Rules:
// Dynamic inclusion ensures sparse checkouts (e.g. CI virtual Mac runners building only :reveila:core)
// do not fail when unneeded subproject folders are omitted.

val subprojects = listOf(
    ":reveila:core" to "reveila/core",
    ":reveila:ext" to "reveila/ext",
    ":reveila:rt" to "reveila/rt",
    ":server:core" to "server/core",
    ":server:ktor" to "server/ktor",
    ":spring:core" to "spring/core",
    ":android" to "android",
    ":apps:java-test" to "apps/java-test",
    ":apps:Aegin" to "apps/Aegin"
)

for ((name, dir) in subprojects) {
    if (file(dir).isDirectory) {
        include(name)
    }
}
