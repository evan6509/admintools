package com.echubbuck.admintools.paper;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.block.DoubleChest;
import org.bukkit.inventory.Inventory;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ContainerAuditTest {
    @Test void sharedSessionWritesOnceOnLastCloseAndDisableTouchesNoInventories() throws Exception {
        try (var f = new ViewerFixture()) {
            var auditor = new PaperContainerAuditor(f.plugin);
            var world = mock(World.class);
            String name = UUID.randomUUID().toString();
            when(world.getName()).thenReturn(name);
            var inventory = PaperTestSupport.inventory(Inventory.class, 54);
            when(inventory.getHolder()).thenReturn(mock(DoubleChest.class));
            when(inventory.getLocation()).thenReturn(new Location(world, 2, 3, 4));
            inventory.setItem(0, PaperTestSupport.item(Material.DIAMOND, 11));
            var alice = f.view(f.player("Alice"), inventory);
            var bob = f.view(f.player("Bob"), inventory);
            auditor.onOpen(new InventoryOpenEvent(alice));
            auditor.onOpen(new InventoryOpenEvent(bob));
            inventory.setItem(0, PaperTestSupport.item(Material.DIAMOND, 8));
            auditor.onClose(new InventoryCloseEvent(alice));
            var log = Path.of("logs/admintools/containers", name, "chest_2_3_4.jsonl");
            assertFalse(Files.exists(log));
            inventory.setItem(40, PaperTestSupport.item(Material.EMERALD, 2));
            auditor.onClose(new InventoryCloseEvent(bob));
            assertEquals(1, Files.readAllLines(log).size());
            String line = Files.readString(log);
            assertTrue(line.contains("Alice,Bob"));
            assertTrue(line.contains("\"minecraft:diamond\":3"));
            assertTrue(line.contains("\"minecraft:emerald\":2"));
            auditor.onOpen(new InventoryOpenEvent(alice));
            clearInvocations(inventory);
            auditor.close();
            verifyNoInteractions(inventory);
        }
    }
}
