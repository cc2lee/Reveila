# [ADR-0028]: Community Plugin Pool & Sovereign Distribution Fabric

* **Status:** Accepted
* **Date:** 2026-12-01
* **Tags:** #plugins #pool #cluster #security #sovereign-os

---

## 1. Context & Vision

Reveila-Suite is designed as an **open, Internet-based sovereign OS / runtime fabric**:
1. **Solo & Community Developers** build JVM plugins (Java/Kotlin JAR + JSON manifest) and publish them to a **Global / Community Plugin Pool** (or private enterprise repository).
2. **Instance Owners (Community Members)** browse the pool and explicitly choose which plugins to install on their own Desktop or Headless Server instances—never auto-executing unapproved community code.
3. **Cluster Leads** curate approved plugins and assign them to Worker/Citizen nodes by target (`ALL`, `ROLE:<role>`, `POWER:<tier>`, or `NODE:<nodeId>`), mirroring artifacts locally over LAN when needed.
4. **Sovereign Security Guarantee**: Every downloaded plugin is SHA-256 verified and has its `agency_perimeter` forcefully overwritten by the local instance's `configs/global-perimeter.json` before execution.

Previously, `Reveila.kt` had a path-resolution bug (`properties.getProperty(Constants.SYSTEM_HOME + File.separator + "plugins")`), no `PluginProvisioner` for catalog-based installation, and no Cluster Lead plugin assignment RPCs.

---

## 2. Architecture Overview

```mermaid
flowchart LR
    Dev["Solo Developer"] -->|Publish JAR + manifest + SHA-256| Pool["Community / Enterprise Plugin Pool\n(plugin.pool.url / catalog.json)"]
    Pool -->|Browse & Select| Owner["Instance Owner\n(Desktop / Spring Server)"]
    Pool -->|Mirror & Curate| Lead["Cluster Lead Node\n(/api/cluster/plugins/*)"]
    Lead -->|assignPlugins + Pulse\nreveila_plugin_updates| Worker["Worker / Citizen Node"]
    Owner --> Prov["PluginProvisioner\n1. Atomic Download\n2. SHA-256 Check\n3. global-perimeter.json Merge"]
    Worker --> Prov
    Prov --> CL["ChildFirstURLClassLoader\n${plugin.local.dir}/${pluginId}/"]
    Prov --> Meta["MetadataRegistry\nexportToMCP()"]
```

---

## 3. Resolution & Provisioning Pipeline

### 3.1 Configuration Properties (`configs/reveila.properties`)
| Property | Purpose | Default |
| :--- | :--- | :--- |
| `plugin.local.dir` | Local runtime folder for installed plugin JARs (`${system.home}` expanded) | `${system.home}/plugins` |
| `plugin.repository.path` | Local repository / mirror directory for exported manifests & staged artifacts | `${system.home}/downloads/plugins` |
| `plugin.pool.url` | Primary Community or Enterprise Plugin Pool `catalog.json` URL | *(optional)* |
| `download.base.url` | Fallback base URL (`${download.base.url}/plugins/catalog.json`) | *(optional)* |
| `plugin.selected` | Comma-separated plugin IDs explicitly opted-in by the instance owner | *(empty)* |

### 3.2 Catalog Priority Order (`PluginProvisioner.fetchCatalog`)
1. `plugin.pool.url` (Community or Enterprise Plugin Pool)
2. `${download.base.url}/plugins/catalog.json` (Self-hosted artifact server)
3. `${cluster.leader.url}/api/cluster/plugins/catalog` (Cluster Lead LAN mirror)

### 3.3 Catalog Schema (`catalog.json`)
```json
{
  "plugins": [
    {
      "pluginId": "WeatherTool",
      "displayName": "Community Weather Tool",
      "version": "1.0.0",
      "author": "solo-dev",
      "description": "Retrieves live weather forecasts.",
      "sha256": "<64-char-hex>",
      "jarName": "weather-tool-1.0.0.jar",
      "jarUrl": "WeatherTool/weather-tool-1.0.0.jar",
      "manifestUrl": "WeatherTool/WeatherTool.json",
      "exposeAsTool": true,
      "targetClusterRoles": ["WORKER"],
      "tags": ["weather", "mcp-tool"]
    }
  ]
}
```

### 3.4 Security & Trust Model
1. **Explicit Opt-In Only**: Instances only install plugins explicitly listed in `configs/plugins/*.json`, `plugin.selected`, installed via `/api/settings/plugins/install`, or assigned by an authenticated Cluster Lead.
2. **Integrity Verification**: Every JAR is downloaded to a `.part` temp file and checked against `sha256`. Mismatches delete the file and throw `SecurityException`.
3. **Local Governance Supremacy**: After downloading `<pluginId>.json`, `PluginProvisioner.enforceLocalPerimeter()` invokes `PerimeterEnforcementMerger.updatePluginJson()` with `${system.home}/configs/global-perimeter.json`. A community plugin manifest can never grant itself network access, higher memory, or extra scopes beyond what the instance owner permits.
4. **ClassLoader Isolation**: Each plugin loads inside its own `ChildFirstURLClassLoader` scoped to `${plugin.local.dir}/${pluginId}/` (`RuntimeUtil.createPluginClassLoader`), or inside gVisor (`DockerGuardedRuntime`) when `security-perimeter.isolation = true`.

---

## 4. Cluster Lead Assignment & APIs

- **ClusterService RPCs (`reveila:core`)**:
  - `assignPlugins(target, pluginIds, broadcast = true)` — assigns pool plugins to `"ALL"`, `"ROLE:<role>"`, `"POWER:<tier>"`, or `"NODE:<nodeId>"` and broadcasts on `Constants.CLUSTER_CHANNEL_PLUGIN` (`reveila_plugin_updates`).
  - `getAssignedPlugins(nodeId, clusterRole, computePower)` — returns the union of plugin IDs assigned to a requesting Worker.
  - `fetchAssignedPluginsFromLeader()` — called by Workers during `Reveila.start()` and live on `Constants.CLUSTER_CHANNEL_PLUGIN` pulses (`Reveila.reconcileClusterAssignedPlugins()`) for zero-restart automated upgrades.
- **Headless Server (`spring/core`)**:
  - `SettingsController`: `GET /api/settings/plugins/pool?refresh=false`, `GET /api/settings/plugins/installed`, `POST /api/settings/plugins/install`, `POST /api/settings/plugins/assign`, `DELETE /api/settings/plugins/{pluginId}`.
  - `ClusterController`: `GET /api/cluster/plugins/catalog` and `GET /api/cluster/plugins/files/{pluginId}/{fileName}` (cluster-token protected mirror for Worker/Citizen nodes).
- **Desktop Lead Mirror (`apps/Aegin` `DesktopClusterHttpServer`)**:
  - `GET /api/cluster/plugins/catalog` — serves staged or installed plugin catalog to paired LAN workers.
  - `GET /api/cluster/plugins/files/{pluginId}/{fileName}` — token-authenticated, path-traversal-safe artifact download.
