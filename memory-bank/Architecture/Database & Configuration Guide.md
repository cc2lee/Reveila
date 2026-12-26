# Database & Configuration Guide

## 1. Spring Property & Environment Precedence

Spring Boot resolves `${VARIABLE}` placeholders and environment overrides strictly from highest to lowest priority:

1. **Command-Line Arguments** (Highest) — e.g. `--system.home=C:/path/to/home`
2. **JVM System Properties** — e.g. `-Dsystem.home=C:/path/to/home`
3. **OS / Docker Environment Variables** — e.g. `SYSTEM_HOME` / `REVEILA_HOME`
4. **External Property Files** — `reveila.properties` in `<systemHome>/configs/`
5. **Internal Property Files** (Lowest) — `application.properties` packaged inside the JAR

## 2. System Home Directory Layout

- **Aegin Desktop**: Defaults to `~/.reveila/aegin-home` (overridable via `-Dsystem.home=...`).
  - `configs/` — `reveila.properties`, `browser.json`, `governance-policy.json`, `settings/llm.json`
  - `data/` — `agentsessions.json`, `aegin_prefs.properties`, local stores
  - `logs/` — `reveila.log.*`
  - `models/` — Local GGUF models & `manifest.json`
  - `updates/` — Cluster Lead Patch Server staged `manifest.json` & verified artifacts
  - `web-ui/` — Optional staged Aegin WasmJS bundle served by `DesktopClusterHttpServer`
  - `browser-runtime/cdp-profile/` — Isolated Chrome/Edge profile for `HeadlessChromiumDriver`

## 3. PostgreSQL Initialization (Docker Server Deployment)

When launching `reveila-db-prod` via `docker-compose.prod.yml`:
1. Host directory `${REVEILA_HOME}/data/postgres` is bind-mounted to `/var/lib/postgresql/data`.
2. If empty, PostgreSQL automatically runs `initdb`, creates `reveila_db`, and initializes the `admin` user.
3. If populated (`PG_VERSION` present), PostgreSQL mounts the existing database without re-initializing.

## 4. Database Access Flow

- **Server (`:server:core`, hosted by default in `:server:ktor`; optional `:spring:core` Enterprise shell)**: Shared `JdbcDataStore` (HikariCP + JDBC) with `PgVectorStore` for PostgreSQL/pgvector; `:spring:core` adds optional Spring Security (SAML 2.0 / OIDC / AD-LDAP) and JPA adapters. `server.host=ktor|spring` selects the host (ADR 0029).
- **Core / Edge (`reveila:core` & `apps:Aegin`)**: Uses platform-agnostic `DataService` / `Repository` abstractions backed by local filesystem/JSON/SQLite stores so `commonMain` stays decoupled from Spring/JPA.
