# AdminTools server plugin

One Java 25 JAR for Minecraft 26.2 and 26.3. Spigot provides the baseline API. Paper and Purpur use the same synchronous implementation. Folia loads an isolated scheduler adapter and uses text inventory snapshots with a guarded slot exchange.

## Build and install

From the repository root with a Java 25 JDK, run the following commands. The second command exercises all eight API classpaths.

```sh
./gradlew -p server-plugin build
./gradlew -p server-plugin testPlatforms
```

This standalone Gradle build uses the repository wrapper, selected common Java files in `version-26-2` and regression tests in `paper-26-2`. It does not configure Loom or change the root build. The JAR includes Gson 2.10.1. No client install is needed.

1. Stop the server. Back up `config/admintools/` and `logs/admintools/` before switching adapters.
2. Put **only** `server-plugin/build/libs/admintools-server-1.0.0.jar` in the server's `plugins/` directory for AdminTools. Remove any previous AdminTools JAR first. Both plugins use the same name, commands and files.
3. Start with Java 25. Check the enable message for `Platform` on Spigot, Paper and Purpur or `FoliaPlatform` on Folia. Use the console or an operator account for grants. Restart the server for plugin upgrades.

## Commands and access

Operators bypass permission checks. Other players can use Bukkit permissions or UUID grants from `/adminaccess`. Console can manage grants and run audit commands. Inventory viewers require a player. Player inventory operations require a live online target.

| Command | Permission or restriction |
| --- | --- |
| `/invsee <player>` | `admintools.invsee` or `admintools.invsee.edit`. Shows 36 storage slots including the hotbar. Self-view is refused. |
| `/invsee <player> edit` | `admintools.invsee.edit`. Both players must be in survival or adventure. |
| `/invsee <player> edit <target-slot> <your-slot>` | Folia only, after opening an edit preview. |
| `/endersee <player>` | `admintools.endersee`. Read-only ender chest. |
| `/adminaccess grant\|remove <online-name\|uuid> <node>` | Operator or console. A full UUID works while the player is offline. |
| `/adminaccess list <online-name\|uuid>` | Operator or console. Lists stored grants, excluding external permission providers. |
| `/adminitem give\|remove <player> <item> [count]` | `admintools.adminitem.give` or `admintools.adminitem.remove`. Count defaults to 1 and must be 1–99. Reports actual quantity. Removal matches material, including named or enchanted variants. |
| `/itemtrace <uuid> [page]` | `admintools.itemtrace`. Pages 1–100, ten newest-first events per page. Find UIDs in ledger files or duplicate warnings. |
| `/containertrace <x> <y> <z> [world]` | `admintools.containertrace`. Latest ten completed sessions for a supported loaded container. Console must supply the world. |
| `/admintools reload` | Operator or console. Reloads settings and grants. |

For example, `/adminaccess grant Alex admintools.invsee` allows viewing only. The wildcards `admintools.*` and `admintools.adminitem.*` cover their respective commands. Neither confers operator status.

### Safe edits

- **Spigot, Paper and Purpur** use refreshing chest views. Shift-click moves a whole stack into the first empty storage slot on the other side. Press a number key over a target slot to swap with that hotbar slot. Use an empty cursor. Cursor pickup or placement, drags, offhand swaps, drops, creative cloning, collection, bundles and partial merges are blocked. Closing a view never writes a snapshot back.
- **Folia** sends read-only text snapshots of occupied slots. The target's entity scheduler captures the text and the viewer's scheduler rechecks access before delivery. For editing, stand in the same owned region and run `/invsee Alex edit`, then e.g. `/invsee Alex edit 10 0` to exchange Alex's slot 10 with your first hotbar slot. The single-use preview lasts 30 seconds. Slots are 0–35, with hotbar 0–8. Both live slots must still match. No remote edit, stale preview or cross-region inventory write is queued. Player-issued `/adminitem` also requires local ownership. Console mutations follow the target's entity scheduler. Retired or replaced players can cause queued work to be discarded without a reply.
- Both paths recheck access and live state. A failed two-slot exchange attempts to restore both original stacks. Bukkit provides no crash-atomic transaction across players. Avoid other plugins that bypass inventory cancellations or rewrite the same slots.

## Data and limits

Files are relative to the server working directory, matching the existing Paper adapter.

- `config/admintools/config.json` controls `enable_inventory_viewer`, `enable_ender_chest_viewer`, `enable_container_audit` and `log_actions_to_file` (default true), `invsee_edit_mode` and `detect_creative_duplicates` (default false), and `ledger_max_entries` (hot checkpoint limit 5000, minimum 100). Default edit mode still requires edit permission.
- `config/admintools/permissions.json` contains UUID grants. Legacy `roles.json` is read if the grants file is missing. Grant changes publish only after successful file replacement.
- `config/admintools/item_ledger.json` and `paper_item_locations.json` are checkpointed every 600 ticks and at shutdown. Movement and duplicate logs append to `logs/admintools/item_ledger.jsonl` and `item_duplicates.jsonl`. Administrative changes and views go to the console and optionally `actions.log`. History queries use a background reader and deliver through the owning scheduler. Active overflow is indexed by UID in `item_ledger.json.cold/`. Keep this directory, numbered JSONL segments, location generation markers and backups together. See [storage and recovery](../README.md#storage-and-recovery). Checkpoint and append I/O can delay ticks. Snapshots are separate files and can lag the logs after a crash.
- Player storage and ender chests are sampled every five ticks. Offline records survive logout and restart. The plugin never loads or edits offline player data. Armor, offhand, cursor and ground items are outside tracking. Single-stack-limit items carry an `admintools:uid` persistent data tag. Stackable items use best-effort slot, material and metadata matching. Old Paper fingerprints migrate once by slot and material. Splits, merges, rapid changes and transfers across independent Folia samples can be ambiguous. Independent samples must confirm both owners before a cross-region alert. Duplicate warnings are advisory and never remove items.
- Physical chests, double chests, barrels and shulker boxes record net material changes across overlapping viewers in `logs/admintools/containers/`. The last close completes a session. Changes outside sessions, per-click attribution and incomplete sessions during shutdown or disabling the audit are omitted. Quit or loss of ownership releases session membership. Incomplete last closes are discarded. Folia skips reads without region ownership, including a neighboring chunk margin for double chests.
- No packet obfuscation or Fabric mixins are included. Use the server's own anti-xray features where available. The shared anti-xray bypass node has no effect here.

## Verification

Tested with Temurin 25.0.3+9 and Gradle 9.5.1. Each test process loads the packaged plugin JAR with one server API. These are API and scheduler tests with fixtures. No live server, client, EULA or existing world was involved.

| API | Minecraft 26.2 | Minecraft 26.3 |
| --- | --- | --- |
| Spigot | `26.2-R0.1-SNAPSHOT` | `26.3-R0.1-SNAPSHOT` |
| Paper | `26.2.build.135-stable` | `26.3.build.278-stable` |
| Purpur | `26.2.build.2633-stable` | `26.3.build.2662-stable` |
| Folia API and scheduler dev bundle | `26.2.build.7-beta` | `26.3.build.31-stable` |

The tested Spigot snapshot JARs have SHA-256 digests `8c7bd2071d8fb85afa1331b3aa240a8507a73b5f661fa7084edcd06a2d9725f8` (26.2) and `41f378819cdcac9cdb773d5573e6cac5f2ad4db93bdd14a4ba9f4575ac0cd4d5` (26.3).

Tests cover plugin metadata and API linkage, grant persistence and failure, offline identity, concurrent checkpoints, duplicate alerts, command attribution, shared container sessions, stale edits, simultaneous viewers, quantity limits, write rollback and permission revocation. The Folia suites also compile the matching upstream global and entity scheduler sources against small test-only handles and exercise migration between region threads, retirement and shutdown. Test reports are under `server-plugin/build/reports/tests/`.
