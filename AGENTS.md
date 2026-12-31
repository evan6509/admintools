# AGENTS.md — AdminTools (Fabric Mod)

## Project state

Fabric mod providing server-authoritative admin tools. The multi-project Gradle
build has the following targets.

| Module | Target | Build command |
|---|---|---|
| `version-26-2` | MC 26.2, Java 25 | `./gradlew :version-26-2:build` |
| `version-26-3` | Fabric MC 26.3, Java 25 | `./gradlew :version-26-3:build` |
| `version-26-4` | Fabric MC 26.4, Java 25 | `./gradlew :version-26-4:build` |
| `version-26-4-1` | Fabric MC 26.4.1, Java 25 | `./gradlew :version-26-4-1:build` |
| `paper-26-2` | Paper 26.2, Java 25 | `./gradlew :paper-26-2:build` |

- `build-26-2/` is a **stale standalone snapshot** (git-tracked, predates the item
  identity feature — no `ItemTraceCommand`, no mixins). Do not edit it;
  `version-26-2/` is canonical.
- The module uses **Mojang official mapping names** (not Yarn): `Component` not
  `Text`, `AbstractContainerMenu` not `Menu`, `Identifier` not `ResourceLocation`.
- Default JDK on this machine is 25.

## Features

| Feature | Command | Notes |
|---|---|---|
| Player inventory viewer | `/invsee <player> [edit]` | 36-slot vanilla chest GUI backed by the target's real `Inventory`; `edit` makes it writable |
| Ender chest viewer | `/endersee <player>` | 27-slot single-chest GUI, read-only |
| Per-player command access | `/adminaccess grant\|remove\|list` | UUID-keyed grants in `config/admintools/permissions.json`; OP4 bypasses grants |
| Item identity & anti-dupe (26.2) | `/itemtrace <uuid> [page]` | Per-stack persistent identity (`admintools:uid` inside vanilla custom data), paged durable movement log, duplicate detection |
| Admin item give/remove (26.2) | `/adminitem give\|remove` | Grants items with `ADMIN_GIVE` identity / removes items with `ADMIN_REMOVE` |
| Container audit | `/containertrace <x> <y> <z> [dimension]` | Shared-session audit for chests (including double chests), barrels, and shulker boxes |
| Anti-xray | Packet obfuscation | Fabric integrates the attributed DrexHD/AntiXray engine; Paper uses its native anti-xray pipeline |

On Fabric, viewer, trace and item commands accept their per-player permission
node or OP4 (`Permissions.COMMANDS_OWNER`). Only OP4 can use `/adminaccess`
and `/admintools reload` or receive duplicate alerts. Wildcard grants do not
confer OP4. Viewers are also toggleable via config (`enable_inventory_viewer`, etc.).

### Fabric item identity system

- Every stack gets a persistent `admintools:uid` key inside vanilla
  `minecraft:custom_data` on first observation (not re-generated on copy;
  survives moves/restarts). `DataComponentPatchNetworkMixin` strips the key
  from outbound item packets, so it never syncs to clients. The legacy custom
  component remains registered only to migrate items saved by older builds;
  `RegistrySyncCompatibilityMixin` prevents that legacy-only entry from making
  Fabric API reject vanilla clients. Other mods' custom component entries still
  trigger Fabric's normal client compatibility check.
- `ItemStackMatchingMixin` exempts the uid from `isSameItemSameComponents` so
  vanilla stacking/splitting/merging is unaffected.
- Partial stacks are re-identified directly in `ItemStack.split` with `SPLIT`
  lineage; merges record `MERGE` (absorbed parent); player↔player moves
  are correlated as `TRANSFER`.
- Persistence: `config/admintools/item_ledger.json` (snapshot) +
  `logs/admintools/item_ledger.jsonl` (events) + `item_duplicates.jsonl`.
- `ItemDuplicateDetector` flags the same uid in ≥2 independent locations (player
  inventories/ender chests) — alert-only, no auto-removal; creative excluded by
  `detect_creative_duplicates` config.
- Mixins (26.2): `DataComponentPatchNetworkMixin` (outbound UID filtering),
  `RegistrySyncCompatibilityMixin` (legacy-only registry compatibility),
  `ItemStackMatchingMixin`, `ItemStackSplitMixin`, `PlayerItemMixin` (pickup/drop), `ItemEntityMixin`
  (spawn), `BlockItemPlaceMixin` (place).
  `admintools.mixins.json` is `required: true` — a missed injection crashes the
  game, it does not just log.

### Anti-xray (Fabric)

- Fabric sources live under `com.echubbuck.admintools.antixray` and are adapted
  from DrexHD/AntiXray's MIT-licensed 26.1 branch. Keep the upstream license in
  the JAR and update `THIRD_PARTY_NOTICES.md` if the provenance changes.
- `admintools-antixray.mixins.json` has 15 required server mixins covering chunk
  serialization, palette preparation, packet readiness, block updates, and
  world controller initialization. Its access widener is
  `admintools.accesswidener`. 26.3, 26.4 and 26.4.1 use `admintools-antixray-26-3.mixins.json`,
  which only swaps in `ClientboundLevelChunkWithLightPacketMixin26_3` because the
  chunk packet became a record. Keep the two lists otherwise identical.
- `AntiXrayMixinPlugin` skips every engine mixin when `AntiXrayCompatibility`
  finds `blindstone` or `antixray`. Do not replace this with a runtime flag: the
  hooks alone break Blindstone's chunk delivery. Code outside the engine must not
  assume `ServerLevel` implements `ILevel`.
- Read scoped arguments with `Arguments.orNull` when another mod can reach the
  hook without the vanilla send path. Obfuscation must always release its packet,
  even on failure, or the player's connection stalls.
- Fabric configuration is `config/admintools/antixray.toml`; `/admintools
  reload` rebuilds the controller for every loaded dimension. `Config.read`
  validates types, and the reload builds every controller before replacing any;
  keep it all-or-nothing. New settings need an entry in `ConfigValidator`.
- With `usePermission = true`, OP4 and players granted
  `admintools.antixray.bypass` see unobfuscated chunks.
- Do not port these server internals into `paper-26-2`; Paper already runs its
  own optimized anti-xray implementation from its world configuration.

### Paper adapter (26.2)

- `paper-26-2/` is a normal Paper plugin with `plugin.yml`; it targets pinned
  Paper API `26.2.build.121-stable` and builds a self-contained JAR containing
  Gson.
- It compiles the platform-neutral model/config/ledger sources directly from
  `version-26-2/src/main/java/com/echubbuck/admintools/common/`. Keep those
  classes free of Fabric/Minecraft imports. `PermissionManager` is excluded and
  has a Paper-specific counterpart.
- Commands, inventory viewers, lifecycle, scheduling, and container sessions
  use supported Paper APIs only.
- Non-stackable items retain a PDC UID. Stackable items deliberately do not:
  distinct PDC values alter vanilla stack equality. Their Paper identity is a
  persisted, best-effort slot observation and cannot provide Fabric's exact
  split/merge guarantees.

## Architecture — read before editing

- **Fabric adapters.** All Fabric targets share `gradle/fabric.gradle`, the
  canonical Java sources and logic tests. Fabric 26.2 and 26.3 add
  `version-26-2/src/compat/java` for command arguments, viewer slots and the
  legacy UID registration hook. The 26.3 module provides the player-drop
  and chunk-packet record mixins shared with 26.4 and 26.4.1.
- **Fabric 26.4 and 26.4.1.** `gradle/fabric-26-4.gradle` selects the 26.3 mixin configs and
  `version-26-4/src/main/java` adapters. Use serializable Minecraft arguments,
  Fabric permission predicates and server-only suggestions. Register the legacy
  UID at the built-in root builder's freeze so it stays last in registry order.
  Each module requires its exact Minecraft version. GameTest classes and
  entrypoints are excluded from production jars.
- **Common classes are vendored in `version-26-2`.** The module owns its copy of
  `com.echubbuck.admintools.common.*` under `src/main/java` and builds a
  self-contained jar. Platform-neutral files in that package are also compiled
  into the Paper module; do not add loader-specific imports to them.
- **No client source set, no client entrypoint.** There is no `src/client/java`
  and no `client` entrypoint in `fabric.mod.json` (`environment: "server"`). The
  viewer GUIs are vanilla `ChestMenu` subclasses (`InvSeeScreenHandler`,
  `EnderSeeScreenHandler`) opened via `SimpleMenuProvider` and rendered by the
  vanilla client screen — there are no custom `Screen` classes.
- The version module holds: commands, screen handlers, event hooks, and the
  `AdminToolsMod` initializer (static singletons exposed via getters).
- Permission gates use UUID-keyed grants from `PermissionManager`, with OP4 as a
  universal bypass.

## Key build details

- Gradle 9.9.4 (wrapper) and Loom 1.20.2.
- All Fabric targets use `net.fabricmc.fabric-loom` (non-obfuscated pipeline) and
  `--release 25`.
- Dependencies: Gson 2.10.1, toml4j 0.7.2 (bundled, for
  `antixray.toml`), Fabric Loader, and Fabric API. No third-party mod
  dependencies.
- Paper uses Paper API build 121 as `compileOnly` and bundles Gson 2.10.1.

### 26.2 API details

| Area | 26.2 |
|---|---|
| Render class | `GuiGraphicsExtractor` |
| `Screen` background hook | `extractBackground(GuiGraphicsExtractor, int, int, float)` |
| `Screen` main render | `extractRenderState(GuiGraphicsExtractor, int, int, float)` |
| Textured blit pipeline | `RenderPipelines.GUI_TEXTURED` in `net.minecraft.client.renderer` |
| `ServerTickEvents` | `START_LEVEL_TICK` / `StartLevelTick` |
| Loader requirement | `>=0.19.3` |

## Tests

- `./gradlew :version-26-2:runUnitTests` — dependency-free logic tests. This is a
  plain `main`-class runner (`ItemLogicTestRunner`), **not JUnit**.
- `./gradlew :version-26-2:runGametest` — `@GameTest` methods, which live in
  `src/main/java/com/echubbuck/admintools/test/` (not `src/test`).
- `runGametestBlindstone` (all Fabric modules) runs the same suite beside an
  empty mod with Blindstone's ID and proves the anti-xray engine stays unloaded.
- `./gradlew :paper-26-2:build` — compiles and packages the Paper adapter.

- `./gradlew :version-26-3:runUnitTests` and `:version-26-3:runGametest` reuse
  the canonical suites. Use Java 25 and `--no-daemon --max-workers=1`.
- `python3 tests/test_fabric_targets.py [--jars]` checks target contracts.
- 26.3 builds against Fabric API 0.163.0 because Blindstone pins it exactly. Test
  newer versions with `-Pfabric_api_version_26_3=0.165.0+26.3` before raising it.
- Use `./gradlew runGametest runGametestBlindstone` to exercise every Fabric
  target. The 26.4 and 26.4.1 suites also check per-player command permissions and vanilla
  container slot sections. Connected-client gameplay remains unverified.

## Manual testing (26.2)

```bash
./test-server/run-26-2.sh            # = ./gradlew :version-26-2:runServer (foreground, Ctrl+C)
./test-server/run-26-2.sh --offline  # if Gradle can't reach the network
```

- Listens on `localhost:25565`; server data (world/logs/config) goes to
  `version-26-2/run/` (gitignored). `test-server/` is itself gitignored — a
  local-only helper.
- The server runs commands and item tracking. Viewer GUIs use
  vanilla menu types, so vanilla clients can connect without AdminTools, Fabric
  Loader, or Fabric API installed.
- Make yourself OP4 in the server console (`op <name>`) to manage AdminTools access.

## Git workflow

Conventional-commit style (`feat:`, `refactor:`, `chore:`). Commit after each
logical unit. Cross-platform changes must build both modules. GitHub releases
attach both the Fabric and Paper JARs.
