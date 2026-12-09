# ADR 0029: Decoupled Ktor Default Server & Optional Spring Boot Enterprise Security Shell

**Status:** Accepted  
**Date:** December 2026  
**Deciders:** Charles Lee (Founder & Chief Architect)

---

## 1. Context & Problem Statement

Originally, Reveila's headless server host ran inside Spring Boot (`:spring:core` + `:spring:admin`) to leverage three capabilities:
1. **Enterprise Security** (Multi-tenant OIDC, SAML 2.0, Active Directory / LDAP, RBAC).
2. **Monitoring & Admin** (Spring Boot Actuator + Spring Boot Admin Server).
3. **JPA Data Access** (Spring Data JPA / Hibernate).

An architectural audit revealed significant overlap with Reveila's own Kotlin Multiplatform runtime (`:reveila:core` + `:reveila:ext` + `:reveila:rt`):
- **Enterprise Security** was the only pillar delivering substantial, hard-to-replace value (`SecurityConfig`, multi-tenant OIDC/JWT/SAML2/AD-LDAP).
- **Monitoring & Admin** was underutilized (`:spring:admin` was a 15-line shell not wired in config, while Reveila already provides `FlightRecorder`, `PerformanceTracker`, and `ClusterService`).
- **JPA / Hibernate** only backed 6 simple tables while requiring heavy adapter plumbing (`BaseRepository` + `GenericRepository`), and heavy data features (`PgVectorStore`, `ClusterSyncService`) already bypassed JPA for raw JDBC.
- Pure JVM server logic (`ServerLocalModelManager`, `PgVectorStore`, task/config/cluster/webhook handlers) was unnecessarily coupled to `:spring:core`.

---

## 2. Decision

Adopt a **Hexagonal Server Architecture** with a **zero-Spring Ktor server as the default host** and a **slimmed Spring Boot Enterprise Security shell as a configuration-driven opt-in**:

| Module | Role | Output Artifact | Spring Dependency |
| :--- | :--- | :--- | :--- |
| `:server:core` | Shared pure-JVM server core: `ReveilaServerRuntime`, `ServerPlatformAdapter`, `ServerApiHandlers`, `JdbcDataStore` (HikariCP + JDBC), `PgVectorStore`, `ServerLocalModelManager`, `ClusterBridgeService`, `OversightTokenAuthority`. | Library JAR | **None** |
| `:server:ktor` | **Default** lightweight HTTP/WebSocket host (Ktor Netty, Jackson, CORS, StatusPages, Local/Basic + OIDC/JWT JWKS + JIT/Cluster auth, bundled Aegin WasmJS UI). | `reveila-server-ktor.jar` | **None** |
| `:spring:core` | **Optional Enterprise Opt-In** shell keeping Spring Security (Multi-Tenant SAML 2.0, OIDC, AD/LDAP) and thin REST controllers delegating to `:server:core`. `:spring:admin`, AOP governance stubs, and duplicated services are removed. | `reveila-server-spring.jar` | Spring Boot + Security |

### Configuration-Driven Host Selection
In `system-home/standard/configs/reveila.properties` (or via `REVEILA_HOST` env var):
```properties
# Default lightweight Ktor server (zero Spring Boot):
server.host=ktor

# Enterprise opt-in (built-in SAML 2.0 / Multi-Tenant OIDC / AD-LDAP):
# server.host=spring
```
Both `system-home/standard/bin/startup.bat` and `startup.sh` read `server.host` and launch the corresponding JAR (`reveila-server-ktor.jar` or `reveila-server-spring.jar`).

---

## 3. Consequences

- **Positive:** Default server deployments have zero Spring/Tomcat/Hibernate overhead, faster startup, lower RAM, and a single source of truth for all server API handlers in `:server:core`.
- **Positive:** Enterprise customers requiring built-in SAML 2.0 or AD/LDAP can opt into the Spring Security shell with a single config property (`server.host=spring`), or embed Reveila into an existing Spring Boot application.
- **Trade-off:** Two thin host JARs are maintained (`:server:ktor` and `:spring:core`), though business logic duplication is eliminated because both delegate to `:server:core`.
