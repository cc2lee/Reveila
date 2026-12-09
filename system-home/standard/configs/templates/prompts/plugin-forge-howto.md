# Reveila Plugin Forge — AI Authoring Contract

## 0. When to Use `plugin_forge` (Java) vs. `manage_tasks` (`DECLARATIVE` / `HYBRID`)
- **Prefer `manage_tasks` (`executionMode="DECLARATIVE"` or `"HYBRID"`, `steps=[...]`)** for scheduled workflows, API fetches, JSON/CSV/regex/math transforms, threshold alerts, or chaining existing tools — it requires zero compilation and runs on Mobile, Desktop, and Server.
- **Use `plugin_forge(action="forge")` (compiled Java)** only on JVM Desktop/Server when a reusable custom capability (complex algorithms, intricate parsing/formatting, stateful utilities) cannot be expressed cleanly with declarative step ops.

Follow these exact rules when creating a Reveila plugin via `plugin_forge(action="forge")`:

## 1. Java Source Rules
- **Package:** MUST start with `package com.reveila.forged;` (or a subpackage `com.reveila.forged.<name>;`).
- **Class:** `public class <PluginId>` with a **`public` no-argument constructor** (or default constructor).
- **Methods:** Expose `public` methods taking and returning simple types (`String`, `int`, `long`, `double`, `boolean`, `List`, `Map`).
- **Allowed Imports:** JDK 21 standard library only (`java.util.*`, `java.time.*`, `java.math.*`, `java.text.*`, `java.util.regex.*`, `java.nio.charset.*`, `java.security.*`). **Do NOT import third-party Maven/Gradle libraries** (no Jackson, Guava, Apache Commons, Gson, etc.).
- **Prohibited APIs (blocked by `PluginCodeAuditor`):**
  - `Runtime.getRuntime()`, `ProcessBuilder`
  - `System.exit()`, `Runtime.halt()`
  - `sun.misc.Unsafe`, `setAccessible(true)`, `MethodHandles.privateLookupIn`
  - `System.load()`, `System.loadLibrary()`, `URLClassLoader`, `defineClass()`, `ScriptEngineManager`
  - `Files.delete()` / `Files.deleteIfExists()`

## 2. Minimal Skeleton
```java
package com.reveila.forged;

import java.util.*;

public class MyUtilityPlugin {
    public String transform(String input) {
        if (input == null) return "";
        return input.trim().toUpperCase();
    }
}
```

## 3. Required `plugin_forge(action="forge")` Arguments
- `pluginId`: PascalCase identifier (`[A-Za-z][A-Za-z0-9_-]{1,63}`), matching the class simple name.
- `displayName`: Human-readable name.
- `description`: 1–2 sentence plain-English summary for the user approval card.
- `className`: Fully qualified class name (e.g. `com.reveila.forged.MyUtilityPlugin`).
- `sourceCode`: Complete compilable Java source.
- `methods`: Array of method descriptors (`name`, `description`, `parameters`: `[{name, type, description, isRequired}]`, `return`).
- `smokeTestMethod`: Name of a deterministic method on the class to execute in isolation.
- `smokeTestArgs`: Array of sample arguments for `smokeTestMethod`.
- `autonomousTrigger`: `false` if requested by the user, `true` if proposed autonomously due to a capability gap.
