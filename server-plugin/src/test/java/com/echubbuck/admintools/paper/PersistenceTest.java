package com.echubbuck.admintools.paper;

import com.echubbuck.admintools.common.PermissionNodes;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PersistenceTest {
    @TempDir Path dir;

    @Test void grantsSurviveRestartFailedReloadAndFailedSave() throws IOException {
        var path = dir.resolve("permissions.json");
        var permissions = new PaperPermissionManager(path);
        var player = PaperTestSupport.player("Alice");
        UUID id = player.getUniqueId();
        assertFalse(permissions.canUse(player, PermissionNodes.ADMINITEM_REMOVE));
        permissions.change(id, PermissionNodes.ADMINITEM_ALL, true);
        var loaded = new PaperPermissionManager(path);
        assertTrue(loaded.canUse(player, PermissionNodes.ADMINITEM_REMOVE));
        assertFalse(loaded.canUse(player, PermissionNodes.INVSEE_EDIT));
        Files.writeString(path, "{");
        assertFalse(loaded.load());
        assertTrue(loaded.canUse(player, PermissionNodes.ADMINITEM_GIVE));
        Files.delete(path);
        Files.createDirectory(path);
        assertThrows(IOException.class, () -> loaded.change(id, PermissionNodes.ADMINITEM_ALL, false));
        assertThrows(IOException.class, () -> loaded.change(id, PermissionNodes.INVSEE_EDIT, true));
        assertTrue(loaded.canUse(player, PermissionNodes.ADMINITEM_GIVE));
        assertFalse(loaded.canUse(player, PermissionNodes.INVSEE_EDIT));
    }

    @Test void invalidViewerFlagsCannotEnableAnEditOnReload() throws IOException {
        var path = dir.resolve("config.json");
        assertFalse(PaperAdminToolsPlugin.settings(path).getBoolean("invsee_edit_mode", true));
        Files.writeString(path, "{\"invsee_edit_mode\":\"true\"}");
        assertThrows(IllegalStateException.class, () -> PaperAdminToolsPlugin.settings(path));
    }

    @Test void corruptSnapshotsAreNeverReplacedWithEmptyData() throws IOException {
        var path = dir.resolve("state.json");
        Files.writeString(path, "{");
        assertThrows(IllegalStateException.class, () -> PaperAdminToolsPlugin.validateLedger(path));
        assertThrows(IllegalStateException.class, () -> new PaperItemTracker(
                mock(com.echubbuck.admintools.common.ItemLedger.class), path));
        assertEquals("{", Files.readString(path));
    }

    @Test void duplicatePdcAlertsAreDurableDeduplicatedAndNeverDeleteItems() {
        try (var f = new TrackerFixture(dir)) {
            f.bukkit.when(Bukkit::getLogger).thenReturn(Logger.getAnonymousLogger());
            var one = f.player("One");
            var two = f.player("Two");
            one.getInventory().setItem(2, PaperTestSupport.item(Material.DIAMOND_SWORD, 1));
            f.tracker.observe(one);
            String uid = f.ledger.recent(1).getFirst().uid();
            two.getEnderChest().setItem(7, one.getInventory().getItem(2));
            when(two.getGameMode()).thenReturn(GameMode.CREATIVE);
            f.tracker.observe(two);
            assertEquals(0, f.ledger.duplicateAlertCount(uid));
            f.tracker.setDetectCreative(true);
            f.tracker.observe(two);
            f.tracker.observe(one);
            assertEquals(1, f.ledger.duplicateAlertCount(uid));
            assertEquals(1, one.getInventory().getItem(2).getAmount());
            assertEquals(1, two.getEnderChest().getItem(7).getAmount());
            f.tracker.flush();
            PaperAdminToolsPlugin.validateLedger(dir.resolve("ledger.json"));
        }
    }

    @Test void independentRegionsAndCheckpointsKeepBothOwners() throws Exception {
        try (var f = new TrackerFixture(dir); var workers = Executors.newFixedThreadPool(3)) {
            var one = f.player("One");
            var two = f.player("Two");
            var first = workers.submit(() -> {
                for (int i = 1; i <= 12; i++) {
                    one.getInventory().setItem(0, PaperTestSupport.item(Material.DIAMOND, i));
                    f.tracker.observe(one);
                }
            });
            var second = workers.submit(() -> {
                for (int i = 1; i <= 12; i++) {
                    two.getInventory().setItem(0, PaperTestSupport.item(Material.DIAMOND, i));
                    f.tracker.observe(two);
                }
            });
            var flush = workers.submit(() -> {
                for (int i = 0; i < 12; i++) f.tracker.flush();
            });
            first.get();
            second.get();
            flush.get();
            assertEquals(24, f.ledger.recent(100).size());
        }
        try (var f = new TrackerFixture(dir)) {
            assertEquals(2, f.ledger.allEntries().size());
            for (var entry : f.ledger.allEntries()) {
                assertEquals(12, entry.count);
                assertEquals(12, f.ledger.eventPageByUid(entry.uid, 1, 10).total());
            }
        }
    }
}
