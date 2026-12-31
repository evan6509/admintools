package com.echubbuck.admintools.common;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Dependency-free unit tests for the item identity / ledger logic.
 *
 * <p>Run with:
 * <pre>
 *   ./gradlew :version-26-2:compileTestJava
 *   java -cp "version-26-2/build/classes/java/main:version-26-2/build/classes/java/test:<gson-jar>" \
 *        com.echubbuck.admintools.common.ItemLogicTestRunner
 * </pre>
 */
public class ItemLogicTestRunner {

    public static void main(String[] args) throws Exception {
        ItemIdentityTest.run();
        ItemLedgerTest.run();
        PermissionManagerTest.run();
        ConfigManagerTest.run();
        AntiXrayCompatibilityTest.run();
        AntiXrayConfigTest.run();
        var readiness = new com.echubbuck.admintools.antixray.util.ActionReadiness();
        var actions = new java.util.ArrayDeque<java.util.function.Consumer<String>>();
        var ready = new java.util.concurrent.atomic.AtomicBoolean();
        var calls = new java.util.ArrayList<String>();
        actions.add(value -> {
            readiness.flush(actions, value);
            throw new IllegalArgumentException("callback");
        });
        readiness.add(() -> true);
        actions.add(calls::add);
        readiness.add(ready::get);
        try {
            readiness.flush(actions, "first");
            throw new AssertionError("callback did not run");
        } catch (IllegalArgumentException expected) {
            eq("callback", expected.getMessage(), "callback failure");
        }
        readiness.flush(actions, "blocked");
        isTrue(calls.isEmpty(), "unready callback ran");
        ready.set(true);
        readiness.flush(actions, "ready");
        eq(List.of("ready"), calls, "reentrant queue order");
        System.out.println("[AdminTools] ALL UNIT TESTS PASSED");
    }

    private static final class AntiXrayCompatibilityTest {
        static void run() {
            isTrue(conflict().isEmpty(), "anti-xray must be active without a conflicting mod");
            isTrue(conflict("admintools", "fabric-api").isEmpty(), "unrelated mods must not disable anti-xray");
            isTrue(conflict("admintools", "blindstone").equals(java.util.Optional.of("blindstone")),
                    "Blindstone must disable anti-xray");
            isTrue(conflict("antixray").equals(java.util.Optional.of("antixray")),
                    "a standalone AntiXray install must disable the integrated copy");
        }

        private static java.util.Optional<String> conflict(String... installed) {
            return com.echubbuck.admintools.antixray.AntiXrayCompatibility.conflictingMod(
                    Set.of(installed)::contains);
        }
    }

    private static final class AntiXrayConfigTest {
        static void run() throws Exception {
            try (var packaged = ItemLogicTestRunner.class.getResourceAsStream("/antixray.toml")) {
                eq(List.of(), com.echubbuck.admintools.antixray.config.ConfigValidator.problems(
                        new com.moandjiezana.toml.Toml().read(packaged)), "packaged anti-xray configuration");
            }
            for (String invalid : List.of("engineMode = 4", "updateRadius = -1", "updateRadius = 5",
                    "maxBlockHeight = 2147483647")) isTrue(!problems(invalid).isEmpty(), invalid);
            eq(List.of(), problems("[custom]\nenabled = false\nhiddenBlocks = []\nunrelated = 1"), "valid table");
            eq(List.of("enabled must be true or false"), problems("enabled = 1"), "wrong default");
            eq(List.of("[the_nether] enabled must be true or false"),
                    problems("[the_nether]\nenabled = \"true\""), "quoted boolean");
            eq(List.of("['minecraft:the_end'] engineMode must be a whole number"),
                    problems("['minecraft:the_end']\nengineMode = \"1\""), "quoted dimension");
            eq(List.of("[a] maxBlockHeight must be a whole number", "[a] updateRadius must be a whole number"),
                    problems("[a]\nupdateRadius = 1.5\nmaxBlockHeight = 99999999999"), "numbers");
            eq(List.of("[a] hiddenBlocks must be a list of quoted block names",
                    "[a] replacementBlocks must be a list of quoted block names"),
                    problems("[a]\nhiddenBlocks = \"stone\"\nreplacementBlocks = [1, 2]"), "block lists");
        }

        private static List<String> problems(String toml) {
            return com.echubbuck.admintools.antixray.config.ConfigValidator.problems(
                    new com.moandjiezana.toml.Toml().read(toml));
        }
    }

    // ---- assertions ----

    static void eq(Object expected, Object actual, String label) {
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError(label + ": expected <" + expected + "> but was <" + actual + ">");
        }
    }

    static void isTrue(boolean cond, String label) {
        if (!cond) throw new AssertionError(label + ": expected true");
    }

    static void isNull(Object o, String label) {
        if (o != null) throw new AssertionError(label + ": expected null");
    }

    // ---- ItemIdentity ----

    static class ItemIdentityTest {
        static void run() {
            Set<UUID> ids = new HashSet<>();
            UUID creator = UUID.randomUUID();
            for (int i = 0; i < 1000; i++) {
                ids.add(ItemIdentity.create("TEST", creator).uid());
            }
            eq(1000, ids.size(), "unique ids");

            ItemIdentity id = ItemIdentity.create("ADMIN_GIVE", creator);
            eq("ADMIN_GIVE", id.creationSource(), "creationSource");
            eq(creator, id.creatorUuid(), "creatorUuid");
            isTrue(id.creationTime() > 0, "creationTime");

            ItemIdentity noCreator = ItemIdentity.create("BREAK", null);
            isNull(noCreator.creatorUuid(), "null creator allowed");

            UUID suppliedUid = UUID.randomUUID();
            ItemIdentity supplied = ItemIdentity.create(suppliedUid, "TEST", creator);
            eq(suppliedUid, supplied.uid(), "supplied uid preserved");
        }
    }

    // ---- ItemLedger ----

    static class ItemLedgerTest {
        static void run() throws Exception {
            Path tmp = Files.createTempDirectory("admintools-test");
            ItemLedger ledger = new ItemLedger(
                    tmp.resolve("item_ledger.json"),
                    tmp.resolve("item_ledger.jsonl"),
                    tmp.resolve("item_duplicates.jsonl"));

            // register + query
            ItemIdentity id = ItemIdentity.create("ADMIN_GIVE", UUID.randomUUID());
            ledger.registerIdentity(id, "minecraft:diamond", 64, "Alice", "player:Alice");
            ItemLedgerEntry entry = ledger.entry(id.uidString());
            eq("minecraft:diamond", entry.itemId, "entry.itemId");
            eq(64, entry.count, "entry.count");
            eq("Alice", entry.currentOwner, "entry.owner");
            eq("ADMIN_GIVE", entry.creationSource, "entry.source");

            // save / reload round-trip
            ledger.save();
            ItemLedger reloaded = new ItemLedger(
                    tmp.resolve("item_ledger.json"),
                    tmp.resolve("item_ledger.jsonl"),
                    tmp.resolve("item_duplicates.jsonl"));
            ItemLedgerEntry r = reloaded.entry(id.uidString());
            eq("minecraft:diamond", r.itemId, "reloaded.itemId");
            eq("Alice", r.currentOwner, "reloaded.owner");

            // update + lineage
            ledger.updateCount(id.uidString(), 40);
            ledger.setOwnerLocation(id.uidString(), "Alice", "player:Alice");
            ledger.addParent(id.uidString(), "parent-uid");
            ledger.setStatus(id.uidString(), "ACTIVE");
            ItemLedgerEntry e2 = ledger.entry(id.uidString());
            eq(40, e2.count, "updated count");
            isTrue(e2.parents.contains("parent-uid"), "parent added");

            // events + queries
            String uid2 = UUID.randomUUID().toString();
            ledger.recordEvent(ItemMovementEvent.of(uid2, ItemAction.PICKUP, "minecraft:iron_ingot", 1, "Bob", "ground", "Bob", "player:Bob"));
            ledger.recordEvent(ItemMovementEvent.of(uid2, ItemAction.TRANSFER, "minecraft:iron_ingot", 1, "Bob", "Bob", "Carol", "player:Carol"));
            ledger.recordDuplicate(ItemMovementEvent.of(uid2, ItemAction.DUPLICATE_DETECTED, "minecraft:iron_ingot", 2, null, null, null, "Bob slot 3, Carol slot 7"));
            eq(2, ledger.eventsByUid(uid2).size(), "events by uid");
            eq(2, ledger.recent(10).size(), "recent events");
            eq(1, ledger.eventsByOwner("Carol").size(), "events by owner");
            eq(2, ledger.eventsByItem("minecraft:iron_ingot").size(), "events by item");
            eq(1, ledger.duplicateAlerts().size(), "duplicate alerts");

            String pagedUid = UUID.randomUUID().toString();
            for (int i = 1; i <= 15; i++) {
                ledger.recordEvent(ItemMovementEvent.of(pagedUid, ItemAction.UNKNOWN,
                        "minecraft:stone", i, "Alice", "a", "b", "player:Alice"));
            }
            ItemLedger.EventPage firstPage = ledger.eventPageByUid(pagedUid, 1, 10);
            eq(15, firstPage.total(), "persistent history total");
            eq(10, firstPage.events().size(), "persistent first page size");
            eq(15, firstPage.events().getFirst().count(), "persistent history newest first");
            ItemLedger.EventPage secondPage = ledger.eventPageByUid(pagedUid, 2, 10);
            eq(5, secondPage.events().size(), "persistent second page size");
            eq(5, secondPage.events().getFirst().count(), "persistent second page newest");
            eq(1, ledger.duplicateAlertCount(uid2), "persistent duplicate count");
            for (int page : new int[]{10_000_000, Integer.MAX_VALUE}) {
                eq(15, ledger.eventPageByUid(pagedUid, page, 10).total(), "huge page total");
                isTrue(ledger.eventPageByUid(pagedUid, page, 10).events().isEmpty(), "huge page empty");
                isTrue(ledger.eventPageByUid("absent", page, Integer.MAX_VALUE).events().isEmpty(),
                        "huge arguments on missing UID");
            }
            eq(15, ledger.eventPageByUid(pagedUid, 1, Integer.MAX_VALUE).events().size(),
                    "page size safely bounded");
            eq(15, ledger.eventPageByUid(pagedUid, -1, 0).events().getFirst().count(),
                    "invalid arguments normalized");
            Files.writeString(tmp.resolve("item_ledger.jsonl"), "{truncated\nnull\n",
                    java.nio.file.StandardOpenOption.APPEND);
            eq(15, ledger.eventPageByUid(pagedUid, 1, 10).total(), "malformed lines skipped");

            // missing entry
            isNull(ledger.entry(UUID.randomUUID().toString()), "missing entry is null");
            isTrue(ledger.allEntries().size() >= 1, "allEntries non-empty");

            // The configured cap is soft for active identities, which must remain traceable.
            ItemLedger capped = new ItemLedger(
                    tmp.resolve("capped.json"),
                    tmp.resolve("capped-events.jsonl"),
                    tmp.resolve("capped-duplicates.jsonl"));
            capped.setMaxEntries(100);
            String terminalUid = null;
            for (int i = 0; i < 101; i++) {
                ItemIdentity active = ItemIdentity.create("TEST", null);
                capped.registerIdentity(active, "minecraft:stone", 1, "Alice", "player:Alice");
                if (i == 0) terminalUid = active.uidString();
            }
            capped.save();
            eq(101, capped.allEntries().size(), "active identities survive soft cap");
            capped.recordEvent(ItemMovementEvent.of(terminalUid, ItemAction.ADMIN_REMOVE, "minecraft:stone",
                    1, "Alice", "Alice", "removed", "removed"));
            capped.setStatus(terminalUid, "REMOVED");
            capped.save();
            eq(100, capped.allEntries().size(), "terminal identity pruned first");
            isNull(capped.entry(terminalUid), "terminal identity evicted");

            ledger.close();
            reloaded.close();
            capped.close();
            ItemLedger reopened = new ItemLedger(tmp.resolve("capped.json"),
                    tmp.resolve("capped-events.jsonl"), tmp.resolve("capped-duplicates.jsonl"));
            var archived = reopened.trace(terminalUid, 1, 10);
            isNull(archived.entry(), "archived metadata absent");
            eq(1, archived.history().total(), "archived history remains readable");
            reopened.setMaxEntries(100);
            String first = null;
            for (int n = 0; n < 400; n++) {
                var identity = ItemIdentity.create("CHURN", null);
                if (n == 0) first = identity.uidString();
                reopened.registerIdentity(identity, "minecraft:apple", 2, "ground", "ground");
                if (n % 100 == 99) isTrue(reopened.save(), "churn checkpoint");
            }
            reopened.close();
            var restored = new ItemLedger(tmp.resolve("capped.json"),
                    tmp.resolve("capped-events.jsonl"), tmp.resolve("capped-duplicates.jsonl"));
            eq(2, restored.entry(first).count, "cold count restored");
            eq(500, restored.allEntries().size(), "churn preserves identities");
            restored.close();

            Path bad = tmp.resolve("bad.json");
            for (String broken : List.of("{", "null", "{\"bad\":{}}")) {
                Files.writeString(bad, broken);
                try {
                    new ItemLedger(bad, tmp.resolve("e"), tmp.resolve("d")).save();
                    throw new AssertionError("Invalid ledger accepted");
                } catch (IllegalStateException expected) {
                    eq(broken, Files.readString(bad), "bad snapshot preserved");
                    eq(broken, Files.readString(tmp.resolve("bad.json.invalid")), "quarantine preserved");
                }
            }
            Path history = tmp.resolve("tail.jsonl");
            var row = ItemMovementEvent.of(uid2, ItemAction.TRANSFER, "minecraft:apple",
                    3, "Zoë", "Alice", "Bob", "slot");
            Files.writeString(history, AuditFiles.JSON.toJson(row));
            AuditFiles.append(history, row);
            Files.writeString(history, "{partial", java.nio.file.StandardOpenOption.APPEND);
            AuditFiles.append(history, row);
            eq(List.of(row, row, row), AuditFiles.recent(history, ItemMovementEvent.class, 10), "tail repaired");
            var indexed = new ItemLedger(tmp.resolve("new.json"), history, tmp.resolve("dupes"));
            eq(3, indexed.eventPageByUid(uid2, 1, 10).total(), "indexed tail");
            try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
                var writes = pool.submit(() -> {
                    for (int n = 0; n < 3000; n++) indexed.recordEvent(n % 3 == 0 ? row : ItemMovementEvent.of(
                            pagedUid, ItemAction.UNKNOWN, "minecraft:stone", n, "É", null, "B", "slot"));
                });
                var reads = pool.submit(() -> {
                    for (int n = 0; n < 20; n++)
                        isTrue(indexed.eventPageByUid(uid2, 1, 10).events().stream().allMatch(row::equals), "mixed UID");
                });
                writes.get();
                reads.get();
            }
            eq(1003, indexed.eventPageByUid(uid2, 1, 10).total(), "concurrent append total");
            indexed.close();
            var restart = new ItemLedger(tmp.resolve("new.json"), history, tmp.resolve("dupes"));
            eq(1003, restart.eventPageByUid(uid2, 100, 10).total(), "indexed restart");
            restart.close();
        }
    }

    // ---- Per-player permissions ----

    static class PermissionManagerTest {
        static void run() throws Exception {
            Path tmp = Files.createTempDirectory("admintools-permissions-test");
            Path permissions = tmp.resolve("permissions.json");
            Path legacy = tmp.resolve("roles.json");
            UUID player = UUID.randomUUID();

            PermissionManager manager = new PermissionManager(permissions, legacy);
            isTrue(manager.grant(player, PermissionNodes.INVSEE_EDIT), "permission grant changes state");
            isTrue(manager.hasPermission(player, PermissionNodes.INVSEE_EDIT), "exact permission");
            isTrue(!manager.hasPermission(player, PermissionNodes.ENDERSEE), "ungranted permission denied");

            manager.grant(player, PermissionNodes.ADMINITEM_ALL);
            isTrue(manager.hasPermission(player, PermissionNodes.ADMINITEM_GIVE), "branch wildcard");
            isTrue(manager.hasPermission(player, PermissionNodes.ADMINITEM_REMOVE), "branch wildcard remove");

            PermissionManager reloaded = new PermissionManager(permissions, legacy);
            isTrue(reloaded.hasPermission(player, PermissionNodes.INVSEE_EDIT), "permission persistence");
            isTrue(reloaded.remove(player, PermissionNodes.INVSEE_EDIT), "permission removal changes state");
            isTrue(!reloaded.hasPermission(player, PermissionNodes.INVSEE_EDIT), "removed permission denied");
            Files.createDirectory(permissions.resolveSibling("permissions.json.tmp"));
            try {
                reloaded.remove(player, PermissionNodes.ADMINITEM_ALL);
                throw new AssertionError("Failed save succeeded");
            } catch (IllegalStateException expected) {
                isTrue(reloaded.hasPermission(player, PermissionNodes.ADMINITEM_ALL), "grant unchanged");
            }
            Files.delete(permissions.resolveSibling("permissions.json.tmp"));
            reloaded.grant(player, PermissionNodes.ALL);
            isTrue(reloaded.hasPermission(player, PermissionNodes.ENDERSEE), "global wildcard");
        }
    }

    // ---- Configuration reload ----

    static class ConfigManagerTest {
        static void run() throws Exception {
            Path tmp = Files.createTempDirectory("admintools-config-test");
            Path path = tmp.resolve("config.json");
            ConfigManager manager = new ConfigManager(path);
            isTrue(manager.getBoolean("enable_inventory_viewer", false), "default config created");

            Files.writeString(path, "{\"enable_inventory_viewer\":false}");
            isTrue(manager.load(), "valid config reload");
            isTrue(!manager.getBoolean("enable_inventory_viewer", true), "reloaded config applied");
            eq(5000, manager.getInt("ledger_max_entries", 0), "missing defaults merged");

            Files.writeString(path, "{\"enable_inventory_viewer\":\"yes\"}");
            isTrue(!manager.load(), "wrong type rejected");
            Files.writeString(path, "{not valid json");
            isTrue(!manager.load(), "invalid config rejected");
            isTrue(!manager.getBoolean("enable_inventory_viewer", true), "invalid reload preserves settings");
        }
    }
}
