<p align="center">
  <img width="778" height="270" alt="Aelion Aero" src="https://github.com/user-attachments/assets/ca83bb24-7dbb-483b-9eb5-1d88cbcdf016" />
</p>

# Aelion Aero

[![CI](https://github.com/Aelion-Solutions/aelion-aero/actions/workflows/ci.yml/badge.svg)](https://github.com/Aelion-Solutions/aelion-aero/actions/workflows/ci.yml)
[![Latest Release](https://img.shields.io/github/v/release/Aelion-Solutions/aelion-aero)](https://github.com/Aelion-Solutions/aelion-aero/releases)
[![License](https://img.shields.io/badge/license-MIT-blue)](LICENSE)

Velocity, Paper/Spigot, and legacy BungeeCord/Waterfall plugins that bridge Minecraft servers and proxies to [Aelion Cloud](https://github.com/Aelion-Solutions/aelion-cloud). Aelion Cloud automatically selects, caches, and installs the matching JAR for each server via [`compat/aero-compat.yml`](compat/aero-compat.yml); manual installation is not normally required.

## Modules & Platform Support

| Module | Artifact | Platform / Runtime |
| --- | --- | --- |
| `aero-api` | `com.aelion.aero:aero-api` (Maven) | Platform-neutral fleet bridge API (Java 8 bytecode) |
| `aero-module-api` | `com.aelion.aero:aero-module-api` (Maven) | API for [Aero modules](#aero-modules), the same on every platform |
| `aero-module-api-bukkit`, `-velocity`, `-bungee` | `com.aelion.aero:aero-module-api-<platform>` (Maven) | Additions to the module API for one platform |
| `aero-common` | (shared library) | Config, control DTOs, Panel HTTP client, shared commands |
| `aero-bukkit-shared` | (shared library) | Shared Bukkit/Paper fleet bridge, events, `/aes` command |
| `aero-bukkit-1_8` | `aero-bukkit-1_8-<version>.jar` | Spigot / Paper **1.8 – 1.12.2** |
| `aero-bukkit-1_13` | `aero-bukkit-1_13-<version>.jar` | Spigot / Paper / Purpur **1.13 – 1.16.5** |
| `aero-paper-1_17` | `aero-paper-1_17-<version>.jar` | Paper / Purpur / Spigot **1.17 – 1.20.6** |
| `aero-paper-1_21` | `aero-paper-1_21-<version>.jar` | Paper / Purpur **1.21.x** (Java 21) |
| `aero-paper-26` | `aero-paper-26-<version>.jar` | Paper / Purpur **26.4.1+** (Java 25) |
| `aero-velocity` | `aero-velocity-<version>.jar` | Velocity **4.4.1+** (Java 25, primary proxy) |
| `aero-bungee` | `aero-bungee-<version>.jar` | BungeeCord / Waterfall (legacy proxy) |

## Developer API (`aero-api`)

`aero-api` lets your plugins read live fleet state, react to fleet/drain updates without polling, publish local game state, and route players without holding Panel credentials.

### Dependency Setup (`maven.aelion.solutions/releases`)

`com.aelion.aero:aero-api` is published publicly to `https://maven.aelion.solutions/releases` (no authentication required):

**Gradle (Kotlin DSL):**

```kotlin
repositories {
    maven("https://maven.aelion.solutions/releases")
}

dependencies {
    compileOnly("com.aelion.aero:aero-api:0.6.71")
}
```

**Gradle (Groovy):**

```groovy
repositories {
    maven { url 'https://maven.aelion.solutions/releases' }
}

dependencies {
    compileOnly 'com.aelion.aero:aero-api:0.6.71'
}
```

**Maven:**

```xml
<repositories>
  <repository>
    <id>aelion-releases</id>
    <url>https://maven.aelion.solutions/releases</url>
  </repository>
</repositories>

<dependencies>
  <dependency>
    <groupId>com.aelion.aero</groupId>
    <artifactId>aero-api</artifactId>
    <version>0.6.71</version>
    <scope>provided</scope>
  </dependency>
</dependencies>
```

Declare `depend: [AelionAero]` (or `softdepend: [AelionAero]`) in `plugin.yml` and obtain `AeroFleetService` from Bukkit's `ServicesManager`:

```java
import com.aelion.aero.api.AeroFleetService;
import org.bukkit.Bukkit;

AeroFleetService aero = Bukkit.getServicesManager().load(AeroFleetService.class);
```

### `AeroFleetService` Overview

| Capability | Methods | Notes |
| --- | --- | --- |
| **Fleet snapshots (zero I/O)** | `isConfigured()`, `snapshot()`, `listServers()`, `listGroups()`, `refresh()` | `snapshot()` returns an atomic immutable `FleetSnapshot(servers, groups, fetchedAtMillis)`. `FleetServerSnapshot` exposes `id()`, `name()`, `proxyName()`, `liveStatus()`, `currentPlayers()`, `maxPlayers()`, `groupId()`, `groupName()`, `joinable()`, `motd()`, and `customState()`. Never call `refresh()` on the primary server thread. |
| **Player routing & actions** | `connectPlayer(uuid, proxyName)`, `transferToServer(uuid, idOrName)`, `transferToGroup(uuid, groupIdOrName)`, `kickPlayer(uuid, message)` | `transferToGroup` selects the joinable member with the fewest online players. Prefer `FleetServerSnapshot#proxyName()` when calling `connectPlayer`. |
| **Fleet Event Bus** | `addFleetListener(Consumer<FleetSnapshot>)`, `removeFleetListener(...)` | Invoked whenever Aero receives a changed (non-304) snapshot. Listeners run on the Aero I/O thread — hop to the primary thread before touching Bukkit world/entity state, or use Bukkit events below. |
| **Local Game State API** | `setLocalState(state)`, `clearLocalState()`, `getLocalState()` | Publishes a normalized game state (trimmed, uppercased, whitespace collapsed to `_`, max 32 chars — e.g. `LOBBY`, `STARTING`, `INGAME`, `ENDING`, `MAINTENANCE`) and triggers a coalesced early status push to the Panel. |
| **Local Joinability Override** | `setLocalJoinable(boolean)`, `clearLocalJoinable()`, `getLocalJoinable()` | Overrides advertised joinability for lobby signs and matchmaking; triggers an immediate coalesced status push. Active graceful drain still forces effective joinability to `false`. |

### Bukkit / Paper Events (`aero-bukkit-shared`)

On Bukkit/Paper backends, Aero fires primary-thread events so dependent plugins never need to poll:

- **`com.aelion.aero.bukkit.event.AeroFleetUpdateEvent`**: fired whenever Aero receives a non-304 updated fleet snapshot (`getSnapshot()`, `getServers()`, `getGroups()`, `getFetchedAtMillis()`).
- **`com.aelion.aero.bukkit.event.AeroDrainEvent`**: fired when the local server enters or cancels graceful drain (`isDraining()`, `getReason()`, `getCountdownSeconds()`, `getTargetGroup()`).

### API Whitelist Guard

Restrict which plugins can invoke `AeroFleetService` via `api.whitelist` in `config.yml`:

- `enabled: true` (`false` by default for backward compatibility)
- `mode: enforce` or `warn`
- `allowed-plugins` and/or `allowed-packages`
- `allow-read-without-whitelist: true` permits unvetted plugins to read snapshots while keeping transfer/kick/refresh/state mutations restricted.

## Aero Modules

A module is a JAR that Aero loads itself, without a plugin of its own. Aelion Cloud puts the modules of a server into Aero's plugin folder, together with a list that has a checksum for each JAR. Without that list, Aero loads nothing and works as before.

```
plugins/AelionAero/          (plugins/aelionaero/ on Velocity)
├── modules.json             list written by Aelion Cloud
└── modules/
    ├── party-1.0.0.jar      the module
    └── party/config.yml     its settings, created on the first start
```

- Modules load when the server starts. To add, update or remove one, restart the server.
- An error in a module is logged and does not stop Aero or other modules.
- If a **required** module does not load on Bukkit or Paper, the readiness gate treats it like a missing required plugin, even if the gate is off in `config.yml`. A proxy keeps running and reports the failure to the panel.
- In `api.whitelist`, a module is called `module:<id>`.

### Writing a Module

Compile against `aero-module-api-bukkit`, `-velocity` or `-bungee` and the API of that server. Anything registered through the context is removed again when the module stops:

```java
public final class HelloModule implements AeroModule<VelocityModuleContext> {
    @Override
    public void enable(VelocityModuleContext context) {
        String greeting = context.config().string("greeting", "Hello");
        context.registerCommand(ModuleCommand.named("hello")
                .permission("hello.use")
                .handler((sender, args) -> sender.send(greeting + " " + sender.name())));
    }
}
```

`aero-module.json` in the root of the JAR describes the module:

```json
{
  "id": "hello",
  "version": "1.0.0",
  "moduleApi": 1,
  "main": { "velocity": "com.example.hello.HelloModule" }
}
```

| Field | Meaning |
| --- | --- |
| `main` | Start class for `bukkit`, `velocity` and `bungee`. A module does not run on a platform that is not listed |
| `minAero` | Oldest Aero version that works, for example `0.7.0` |
| `needs` | Ids of modules that must load first. Their classes are visible to this module |
| `needsPlugins` | Names of plugins whose classes this module uses, for example `["LuckPerms"]`. The module does not load if one is not installed. On Bukkit and BungeeCord, such a plugin may be enabled later than the module |
| `replacesPlugin` | Name of the plugin this module used to be. The module is skipped while that plugin is installed |

Modules see `aero-api`, the module API and the server, but no other classes of Aero, and other plugins only with `needsPlugins`. On Velocity and BungeeCord, a plugin named there also gives access to classes of all other plugins, so do not rely on classes of plugins you did not name. Compile against the API of such a plugin and do not put it into the JAR. Libraries have to be inside the module's JAR; a `Class-Path` in its manifest is ignored. Aero reads the JAR into memory, so version-specific classes of multi-release JARs and libraries that scan the class path do not work.

To try a module on your own server, put the JAR into `modules/` and its id into Aero's `config.yml`:

```yaml
modules:
  local:
    - hello
```

## Proxy & Control Plane Capabilities

### Auto-Scale Join Queue (Velocity)

When a player connects to or transfers into a server group that currently has **0 joinable servers** (such as scale-from-zero or rolling template replacement), Aero's `JoinQueueService` holds the player in a FIFO queue, displays live ActionBar position/countdown feedback, and automatically routes them via `ConnectionTactics` as soon as a joinable backend registers or frees capacity.

Configure in `aero-velocity` `config.yml`:

```yaml
join-queue:
  enabled: true
  max-wait-seconds: 45
  max-queue-size: 200
  actionbar-interval-ms: 1500
  party-pass-seconds: 15
```

Players can inspect or exit their queue with `/ae queue status` and `/ae queue leave`.

Every Aero transfer (queue, `/ae transfer`, `/ae send`, drain, control API and plugin API) holds a slot on its target until the player arrives or fails to connect, so transfers at the same moment cannot share the last free slot.

Plugins can move players together with `AeroFleetService.transferTogether(players, group)`. It picks one server with room for all of them. If there is none, they wait in the queue as a single entry, led by the first player. Smaller entries may pass such a party for `party-pass-seconds`; after that, free slots are kept until it fits. `connectTogether(players, server)` does the same for one specific server, without queueing.

Both calls also work on game servers. Aero then asks the proxy over the `aelion:aero` plugin channel, and the proxy only moves players who are on the server that asked. The proxy drops anything a client sends on that channel.

### Graceful Drain & Maintenance

Graceful drain marks a backend or proxy unjoinable, fires `AeroDrainEvent`, broadcasts countdown titles/chat notices, evacuates online players to a target group (or fallback lobby), and optionally shuts down once empty. Trigger drain from the Panel, `aecli`, or in-game with `/ae drain` / `/aes drain`.

### Loopback Control HTTP API (`127.0.0.1` / `::1`)

AEmon communicates with Aero over a loopback-only HTTP control plane authenticated with `X-Aero-Control-Token` (configured in `aero.ae`, default `127.0.0.1:25580`):

| Endpoint | Purpose |
| --- | --- |
| `GET /v1/health`, `GET /v1/status` | Control plane liveness, runtime metrics, and drain state |
| `GET /v1/backends`, `PUT /v1/backends` | Live proxy backend registry sync |
| `GET /v1/players` | Rich player roster (`uuid`, `name`, `pingMs`, `protocolVersion`, `connectedAtEpochMs`) |
| `POST /v1/players/kick`, `POST /v1/players/transfer` | Targeted kick and server/group transfer |
| `POST /v1/broadcast` | Chat, Title (`message`, `subtitle`, `fadeInMs`, `stayMs`, `fadeOutMs`), or ActionBar broadcasts (global or scoped via `targetPlayers`) |
| `GET /v1/drain`, `POST /v1/drain` | Inspect, start, or cancel graceful drain |
| `POST /v1/fleet-notify` | Push fleet status alerts to subscribed operators |
| `POST /v1/shutdown` | Coordinate clean server shutdown |

## Operator CLI Commands & Permissions

Primary command root is **`/ae`** (alias **`/aec`**) on proxies (Velocity/Bungee) and **`/aes`** on backends (Paper/Spigot).

| Command | Permission | Scope | Description |
| --- | --- | --- | --- |
| `/ae help` / `/aes help` | `aelion.aero.info` | All | Show commands filtered to your permissions |
| `/ae info` / `/aes info` | `aelion.aero.info` | All | Show Aero version, server ID, and panel host (no secrets) |
| `/ae status` / `/aes status` | `aelion.aero.info` | All | Live diagnostics: control plane, panel RTT, ETag 304 hit ratio, TPS/MSPT/heap/players, drain & local state |
| `/ae ping` / `/aes ping` | `aelion.aero.info` | All | Probe Aelion Cloud Panel reachability |
| `/ae servers list [--names]` / `/aes …` | `aelion.aero.info` | All | List fleet servers for this owner |
| `/ae modules` / `/aes modules` | `aelion.aero.info` | All | List Aero modules and why one did not load |
| `/ae modules reload <module>` / `/aes …` | `aelion.aero.admin` | All | Read a module's settings again |
| `/ae reload` / `/aes reload` | `aelion.aero.admin` | All | Reload configuration (and restart Velocity control plane) |
| `/ae kick <player> [message…]` / `/aes …` | `aelion.aero.admin` | All | Kick an online player |
| `/ae transfer <player> server=\|group=` / `/aes …` | `aelion.aero.admin` | All | Transfer an online player to a server or group |
| `/ae send <all\|server:<n>\|group:<n>> <target>` / `/aes …` | `aelion.aero.send` | All | Mass-transfer players between servers/groups |
| `/ae drain <server\|group:<n>\|self\|cancel> [targetGroup] [sec]` | `aelion.aero.drain` | Proxy | Start or cancel graceful drain |
| `/aes drain [targetGroup\|cancel] [sec]` | `aelion.aero.drain` | Backend | Start or cancel local graceful drain |
| `/ae maintenance <on\|off> [group]` / `/aes maintenance <on\|off>` | `aelion.aero.drain` | All | Toggle maintenance mode |
| `/ae broadcast <chat\|title\|actionbar> <msg>` / `/aes …` | `aelion.aero.broadcast` | All | Broadcast announcement (`title` supports `title\|subtitle`) |
| `/ae queue <leave\|status>` | `aelion.aero.info` | Proxy | Inspect or leave the auto-scale join queue |
| `/ae notify [on\|off]` | `aelion.aero.info` | Proxy | Toggle live fleet change notifications in chat |
| `/ae backends [list]` | `aelion.aero.info` | Proxy | List live registered proxy backends |
| `/ae create-server name=<n> template=<tpl>` | `aelion.aero.create` | Proxy | Provision a server (`template=` or `software=` + `version=`) |

**Permission inheritance:** `aelion.aero.admin` implies `info`, `send`, `drain`, and `broadcast`. Each of `create`, `send`, `drain`, and `broadcast` implies `info` without implying one another.

## Configuration & Cloud Auto-Install

- **`config.yml`**: template-safe operator settings (no secrets).
- **`aero.ae`**: identity and credentials (`panelUrl`, `serverId`, `token`, loopback control token), automatically injected by Aelion Cloud.

## Building Locally

Requires **JDK 25** (for `aero-paper-26` and `aero-velocity`) and **JDK 21** (for legacy modules and `aero-api`):

```bash
./gradlew build
./gradlew :aero-api:publishToMavenLocal
```

## License

MIT. See [`LICENSE`](LICENSE).
