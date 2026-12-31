# AdminTools

Server-authoritative admin tools for Minecraft 26.2/26.3 on Fabric and 26.2 on Paper. View
player inventories and ender chests in vanilla GUIs, manage per-player command
access, and audit item and container movement.

## Supported versions

| Module | Platform | Minecraft | Java | Platform version |
|---|---|---|---|---|
| `version-26-2` | Fabric | 26.2 | 25 | Loader >= 0.19.3, Fabric API >= 0.154.2 |
| `version-26-3` | Fabric (review branch) | 26.3 | 25 | Loader >= 0.19.3, Fabric API >= 0.163.0 |
| `paper-26-2` | Paper | 26.2 | 25 | Paper API 26.2 build 121 |

The [standalone server plugin](server-plugin/README.md) is an alternative for
Spigot, Paper, Purpur and Folia on both targets. Install only one adapter.

The current published **v1.0.0 release contains only Fabric 26.2 and Paper 26.2 artifacts**.
Fabric 26.3 is available as source on this review branch and is not yet released.

The modules build server JARs. Install exactly one artifact for
the server platform; clients do not install AdminTools.

## Features

| Feature | Command | Permission | Versions |
|---|---|---|---|
| Player inventory viewer | `/invsee <player> [edit]` | `admintools.invsee` | Fabric, Paper |
| Ender chest viewer | `/endersee <player>` | `admintools.endersee` | Fabric, Paper |
| Per-player command access | `/adminaccess grant\|remove\|list` | Operator | Fabric, Paper |
| Item identity and audit | `/itemtrace <uuid> [page]` | `admintools.itemtrace` | Fabric, Paper* |
| Admin item give/remove | `/adminitem give\|remove <player> <item> [count]` | `admintools.adminitem.*` | Fabric, Paper |
| Container audit | `/containertrace <x> <y> <z> [dimension/world]` | `admintools.containertrace` | Fabric, Paper |
| Anti-xray | Packet obfuscation / Paper native engine | `admintools.antixray.bypass` (Fabric) | Fabric, Paper-native |

- `/invsee` opens a 36-slot vanilla chest GUI backed by the target's real
  inventory; with `edit` (or `invsee_edit_mode` in config) it is writable and
  each item move is attributed to the administrator in the audit log.
- `/endersee` opens a 27-slot single-chest GUI, read-only.
- `/adminaccess` grants AdminTools command permissions directly to player UUIDs;
  Fabric requires OP4 for access management, reload and duplicate notifications.
  UUID grants apply to individual tools. Paper uses its operator flag.
  Open viewers recheck permission and feature toggles. A failed grant save leaves
  the effective grant unchanged.

### Fabric item identity

Every stack is assigned a persistent `admintools:uid` key inside vanilla
`minecraft:custom_data` on first observation. The key is removed from outbound
item packets and ignored during server-side item matching, so vanilla clients
can connect and normal stacking, splitting, and merging are unaffected.

- Splits record `SPLIT` lineage, merges record `MERGE` (absorbed parent), and
  player-to-player moves are correlated as `TRANSFER`. Fabric includes the cursor
  in player observations. A player drop requires a returned item entity. Unexplained
  losses are `UNKNOWN`. Spawned loot has no inferred block breaker. Rapid moves
  between samples and ambiguous merges can leave incomplete lineage.
- `ItemDuplicateDetector` flags the same uid in two or more independent
  locations (player inventories, cursors and ender chests). Detection is alert-only —
  nothing is auto-removed. Creative-mode players are excluded unless
  `detect_creative_duplicates` is enabled.
- Container audit records player sessions for chests, barrels, and shulker boxes,
  including the opener, open duration, and item quantities added or removed.
  Logs are written per container under `logs/admintools/containers/`.
  Double chests share one log. Overlapping viewers produce one session attributed
  to all participants; automated changes during an open session are included in
  its net totals rather than attributed to a specific player.
- Persistence: `config/admintools/item_ledger.json` (snapshot),
  `logs/admintools/item_ledger.jsonl` (movement events), and
  `logs/admintools/item_duplicates.jsonl` (duplicate alerts).
- `/itemtrace` reads the durable movement log and displays it in newest-first,
  ten-event pages. Archived events remain searchable after terminal metadata
  is pruned. History reads run asynchronously and recheck access before delivery.
  Container history requires a loaded location.

### Storage and recovery

Back up the entire `config/admintools` and `logs/admintools` trees together while
the server is stopped. The hot ledger checkpoint retains up to `ledger_max_entries`
records (minimum 100). Active overflow lives under `item_ledger.json.cold/` by UID.
Terminal metadata may be pruned. Keep the cold directory with the snapshot.
Each replacement retains the prior generation as `.bak`. An unreadable ledger or
plugin location snapshot stops initialization and leaves the original in place.
An `.invalid` copy is attempted for diagnosis. Restore a consistent backup before
restarting. Location checkpoints use a generation marker to detect skew, then
reconcile live slots. Separate files can lag each other after a crash.

JSONL files roll into numbered segments at 64 MiB. Keep segments in order.
The first item query indexes existing history. Later queries index appended
bytes and seek to the requested page. After restoring or externally changing
logs, delete their derived `.index` directories while stopped to rebuild them.
Plan disk space and inodes for cold files, indexes and append-only history.
Checkpoint writes, cold reads and event appends can still delay busy ticks.

### Paper item identity

Paper implements the same commands, ledger format, duplicate alerts, and
container session logs using supported Paper APIs. There is one deliberate
platform difference:

- Non-stackable items carry a persistent `admintools:uid` in their Paper PDC,
  allowing durable identity and clone detection.
- Stackable items are correlated through persisted player slot observations.
  A unique PDC on every stack would change vanilla stack equality, so Paper does
  not tag stackable items. Their movement history is best-effort across merges,
  splits, unobserved containers, and restarts.

Fabric remains the platform with exact split lineage and outbound UID hiding,
because those guarantees require its server mixins.

### Anti-xray

The Fabric artifact includes a server-side anti-xray engine adapted from
[DrexHD/AntiXray](https://github.com/DrexHD/AntiXray). It obfuscates serialized
chunk packets without changing world data, so vanilla clients remain fully
compatible. Configuration is per dimension and supports three modes:

- Mode `1` hides fully enclosed configured blocks.
- Mode `2` replaces configured blocks with randomized hidden blocks.
- Mode `3` uses layered randomization and is recommended for slower client
  connections.

It is on by default in the Overworld and Nether of both Fabric versions. Ores
exposed to caves are sent as normal, and chests are never hidden.

When `usePermission` is enabled, OP level 4 bypasses obfuscation and other
players can be granted `admintools.antixray.bypass` with `/adminaccess`.
`/admintools reload` applies changes to every dimension. Chunks that are already
loaded keep their previous replacement blocks until they unload, so restart the
server after turning anti-xray on or raising `maxBlockHeight`.

**Blindstone:** when Blindstone is installed, AdminTools does not load its
anti-xray at all, whatever `antixray.toml` says. Blindstone conceals the same
blocks and rewrites the same packets. The standalone AntiXray mod has the same
effect. The server log and `/admintools reload` say when this happens; every
other AdminTools feature keeps working.

Paper 26.2 already performs anti-xray inside its optimized chunk pipeline.
Enable and configure that native engine in `config/paper-world-defaults.yml`
or a world's `paper-world.yml`; the AdminTools Paper plugin does not replace
Paper's internal implementation.

## Configuration

`config/admintools/config.json` (created on first run):

| Key | Default | Description |
|---|---|---|
| `enable_inventory_viewer` | `true` | Toggle `/invsee` |
| `enable_ender_chest_viewer` | `true` | Toggle `/endersee` |
| `log_actions_to_file` | `true` | Write action log |
| `invsee_edit_mode` | `false` | Make `/invsee` writable by default |
| `detect_creative_duplicates` | `false` | Include creative players in dupe detection |
| `ledger_max_entries` | `5000` | Hot checkpoint limit, minimum 100. Live overflow is stored on disk |
| `enable_container_audit` | `true` | Log player-opened chests, barrels, and shulker boxes |

Per-player grants live in `config/admintools/permissions.json`.
Run `/admintools reload` as OP4 to validate and apply the AdminTools files without restarting.
The Fabric and Paper 26.2 adapters apply valid files independently. JSON flags
must be booleans. A failed file keeps its prior settings.

Fabric anti-xray settings live in `config/admintools/antixray.toml`. The file is
created with overworld mode `3`, Nether mode `1`, and anti-xray disabled by
default for other dimensions. Custom dimensions use a quoted full identifier,
for example `["example:mining_world"]`. Exact identifiers take precedence.
Short names apply only to the Minecraft namespace. Supported ranges are 1–3
for `engineMode`, 0–4 for `updateRadius`, and −32768 to 32768 for
`maxBlockHeight` (rounded down to a section boundary). Block IDs and block tags are accepted;
prefix an entry with `!` to remove it from an earlier tag expansion. A value of
the wrong type, such as `enabled = "true"`, is rejected: a reload keeps every
dimension's previous settings, and the server refuses to start until the setting
named in the error is corrected.

Available `/adminaccess` permission nodes:

- `admintools.invsee` and `admintools.invsee.edit`
- `admintools.endersee`
- `admintools.itemtrace`
- `admintools.containertrace`
- `admintools.adminitem.give`, `admintools.adminitem.remove`, and
  `admintools.adminitem.*`
- `admintools.antixray.bypass` (Fabric, when `usePermission = true`)
- `admintools.*` for all grantable tools

## Building

Requires the Gradle wrapper (Gradle 9.5.1, Loom 1.17.14):

```bash
./gradlew :version-26-2:build   # Fabric 26.2
./gradlew :version-26-3:build   # Fabric 26.3 (review branch)
./gradlew :paper-26-2:build     # Paper
./gradlew -p server-plugin build testPlatforms # standalone, all eight APIs
```

Artifacts:

- `version-26-2/build/libs/admintools-26.2-1.0.0.jar`
- `version-26-3/build/libs/admintools-26.3-1.0.0.jar` (unreleased)
- `paper-26-2/build/libs/admintools-paper-26.2-1.0.0.jar`
- `server-plugin/build/libs/admintools-server-1.0.0.jar`

Pass the same `-PreleaseVersion=...` to both builds for a release.

## Testing

```bash
./gradlew :version-26-2:runUnitTests   # dependency-free logic tests
./gradlew :version-26-2:runGametest    # @GameTest suite
./gradlew :version-26-3:runUnitTests
./gradlew :version-26-3:runGametest
./gradlew :version-26-3:runGametestBlindstone # same suite beside a stand-in Blindstone (also 26.2)
./gradlew :paper-26-2:build           # Paper compile/package check
python3 tests/test_fabric_targets.py
python3 tests/test_fabric_targets.py --jars # after building both Fabric jars
```

Use Java 25 and append `--no-daemon --max-workers=1` for sequential verification.

The GameTest tasks create disposable directories under each module's
`build/gametest/`. The Blindstone stand-in verifies suppression by mod ID.
Connected vanilla clients, third-party plugins and full Blindstone compatibility
still require separate integration testing.

Do not accept the EULA or run the manual server as part of automated verification.

Manual server testing (26.2):

```bash
./test-server/run-26-2.sh            # foreground, localhost:25565
./test-server/run-26-2.sh --offline  # if Gradle can't reach the network
```

Server data goes to `version-26-2/run/`. AdminTools is server-only; clients do
not need the AdminTools jar, Fabric Loader, or Fabric API to connect. The
viewer GUIs use vanilla menu types and are rendered by the vanilla client.
Make yourself OP4 in the server console to manage AdminTools access.

The Paper artifact is copied into a Paper 26.2 server's `plugins/` directory.
Paper operators bypass per-player grants; non-operators can be granted the same
AdminTools permission nodes with `/adminaccess` or a Paper permission plugin.

## Development notes

See [AGENTS.md](AGENTS.md) for architecture details. `build-26-2/` is a stale
standalone Fabric snapshot and must not be edited.

## Releases and branches

Use `codex/development` for ongoing work and merge it into `main` to publish.
Every successful push or merge to `main` builds all supported modules, runs the
logic tests, and publishes a GitHub release with all installable Fabric and Paper
JARs. The workflow increments the highest stable `vMAJOR.MINOR.PATCH` tag's patch
version and embeds that version in the JARs. Retrying an already released commit
reuses its tag. Failed builds do not publish a release. Manual runs on `main`
also publish; explicit stable version tags remain supported.

## License

AdminTools is MIT licensed. The integrated Fabric anti-xray engine is adapted
from DrexHD/AntiXray under the MIT License; see
[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

Paper editable views reject stale displays and stage cursor clicks, shift transfers and hotbar swaps. Failed writes trigger best-effort rollback and verification. Validated drags commit on the next tick after Paper restores the canceled drag cursor, and abort if the view, cursor, or affected live slots change. Self-viewing is rejected. Drop, creative clone, double-click collection, and bundle actions in these views are disabled. Read-only and ender views refresh each tick.
