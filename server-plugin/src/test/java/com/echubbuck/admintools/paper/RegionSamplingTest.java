package com.echubbuck.admintools.paper;

import org.bukkit.Material;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

class RegionSamplingTest {
    @Test void sampleWithManyInactiveOwners(@TempDir Path dir) throws Exception {
        Path state = dir.resolve("state.json");
        var offline = new java.util.LinkedHashMap<String, Object>();
        for (int i = 0; i < 2000; i++) {
            String id = java.util.UUID.randomUUID().toString();
            offline.put("paper:player:" + id + ":inventory:0", java.util.Map.of("playerUuid", id,
                    "uid", java.util.UUID.randomUUID().toString(), "owner", "Offline" + i, "itemId", "minecraft:stone",
                    "count", 1, "fingerprint", "meta:old"));
        }
        com.echubbuck.admintools.common.AuditFiles.save(state, offline);
        try (var f = new TrackerFixture(dir)) {
            var player = f.player("Online");
            for (int slot = 0; slot < 36; slot++)
                player.getInventory().setItem(slot, PaperTestSupport.item(Material.DIAMOND, slot + 1));
            f.tracker.observe(player);
            var bean = (com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean();
            long bytes = bean.getCurrentThreadAllocatedBytes();
            long start = System.nanoTime();
            for (int n = 0; n < 25; n++) f.tracker.observe(player);
            long elapsed = System.nanoTime() - start;
            System.out.println("25 synchronized mock observations with 2000 offline rows: " + elapsed
                    + " ns, " + (bean.getCurrentThreadAllocatedBytes() - bytes) + " allocated bytes");
            assertEquals(36, f.ledger.recent(100).size());
        }
        assertTrue(java.nio.file.Files.readString(state).contains("Offline1999"));
    }

    @Test void destinationFirstTransferDoesNotAlert(@TempDir Path dir) {
        try (var f = new TrackerFixture(dir)) {
            var from = f.player("From");
            var to = f.player("To");
            from.getInventory().setItem(0, PaperTestSupport.item(Material.DIAMOND_SWORD, 1));
            f.tracker.observe(from);
            String uid = f.ledger.recent(1).getFirst().uid();
            to.getInventory().setItem(0, from.getInventory().getItem(0));
            from.getInventory().setItem(0, null);
            f.tracker.observe(to);
            f.tracker.observe(from);
            assertEquals(0, f.ledger.duplicateAlertCount(uid));
            assertEquals("To", f.ledger.entry(uid).currentOwner);
        }
    }
}
