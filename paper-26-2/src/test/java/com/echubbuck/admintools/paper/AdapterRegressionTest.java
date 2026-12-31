package com.echubbuck.admintools.paper;

import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AdapterRegressionTest {
    @TempDir Path dir;

    @Test void invalidCountsStopBeforeTargetOrLogAccess() {
        try (var f = new ViewerFixture()) {
            var sender = f.player("Admin");
            var commands = new PaperAuditCommands(f.plugin);
            for (String verb : new String[]{"give", "remove"})
                for (String count : new String[]{"0", "-1", "100", "2147483648"})
                    commands.execute(sender, "adminitem", new String[]{verb, "Target", "diamond", count});
            f.bukkit.verify(() -> org.bukkit.Bukkit.getPlayerExact("Target"), never());
            verify(f.plugin, never()).itemTracker();
            verify(f.plugin, never()).actionLogger();
        }
    }

    @Test void failedGrantSavePreservesEffectivePermissions() throws Exception {
        var path = dir.resolve("permissions.json");
        var permissions = new PaperPermissionManager(path);
        var id = java.util.UUID.randomUUID();
        assertTrue(permissions.grant(id, "admintools.invsee.edit"));
        Files.createDirectory(dir.resolve("permissions.json.tmp"));
        assertThrows(IllegalStateException.class, () -> permissions.remove(id, "admintools.invsee.edit"));
        assertThrows(IllegalStateException.class, () -> permissions.grant(id, "admintools.endersee"));
        assertTrue(permissions.hasGrant(id, "admintools.invsee.edit"));
        assertFalse(permissions.hasGrant(id, "admintools.endersee"));
        assertTrue(new PaperPermissionManager(path).hasGrant(id, "admintools.invsee.edit"));
    }

    @Test void corruptLocationsBlockEnable() throws Exception {
        Path file = dir.resolve("locations.json");
        Files.writeString(file, "{");
        try (var f = new TrackerFixture(dir)) {
            assertThrows(IllegalStateException.class, () -> new PaperItemTracker(f.plugin, f.ledger, file));
            assertEquals("{", Files.readString(file));
        }
    }

    @Test void replacementDoesNotReuseOccupiedLocation() {
        try (var f = new TrackerFixture(dir)) {
            var player = f.player("Player");
            var items = player.getInventory();
            items.setItem(1, PaperTestSupport.item(Material.DIAMOND, 5));
            f.tracker.scanNow();
            String original = f.ledger.recent(1).getFirst().uid();
            var replacement = PaperTestSupport.item(Material.DIAMOND, 5);
            replacement.editPersistentDataContainer(pdc ->
                    pdc.set(NamespacedKey.fromString("example:name"), PersistentDataType.STRING, "new"));
            items.setItem(1, replacement);
            f.tracker.scanNow();
            var live = f.ledger.allEntries().stream().filter(e -> "Player".equals(e.currentOwner)).toList();
            assertEquals(1, live.size());
            assertNotEquals(original, live.getFirst().uid);
            assertEquals(5, live.getFirst().count);
        }
    }

    @Test void canceledOpensAndUnloadedQueriesDoNotReadBlocks() {
        try (var f = new ViewerFixture()) {
            var auditor = new PaperContainerAuditor(f.plugin);
            var viewer = f.player("Viewer");
            var world = mock(World.class);
            when(viewer.getWorld()).thenReturn(world);
            when(world.getMaxHeight()).thenReturn(320);
            var inventory = PaperTestSupport.inventory(Inventory.class, 27);
            var event = new InventoryOpenEvent(f.view(viewer, inventory));
            event.setCancelled(true);
            clearInvocations(inventory);
            auditor.onOpen(event);
            verifyNoInteractions(inventory);
            auditor.trace(viewer, new String[]{"-1", "2", "3"});
            verify(world).isChunkLoaded(-1, 0);
            verify(world, never()).getBlockAt(anyInt(), anyInt(), anyInt());
        }
    }
}
