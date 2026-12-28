package com.echubbuck.admintools.paper;

import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.*;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Test;

import static com.echubbuck.admintools.paper.PaperTestSupport.item;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ConservationTest {
    private static void shift(ViewerFixture f, Player viewer) {
        var e = new InventoryClickEvent(viewer.getOpenInventory(), InventoryType.SlotType.CONTAINER,
                0, ClickType.SHIFT_LEFT, InventoryAction.MOVE_TO_OTHER_INVENTORY);
        f.viewer.onClick(e);
        assertTrue(e.isCancelled());
    }

    @Test void staleViewAndTwoViewersCannotDuplicateAStack() {
        try (var f = new ViewerFixture()) {
            var target = f.player("Target");
            var first = f.player("First");
            var second = f.player("Second");
            target.getInventory().setItem(0, item(Material.DIAMOND, 10));
            f.viewer.openInventory(first, target, true);
            f.viewer.openInventory(second, target, true);
            target.getInventory().setItem(0, item(Material.DIAMOND, 6));
            shift(f, first);
            assertNull(first.getInventory().getItem(0));
            shift(f, second);
            shift(f, first);
            assertNull(target.getInventory().getItem(0));
            assertNull(first.getInventory().getItem(0));
            assertEquals(6, second.getInventory().getItem(0).getAmount());
            second.closeInventory();
            assertNull(target.getInventory().getItem(0));
        }
    }

    @Test void canceledUnsupportedAndRevokedClicksCannotTouchLiveSlots() {
        try (var f = new ViewerFixture()) {
            var target = f.player("Target");
            var admin = f.player("Admin");
            target.getInventory().setItem(0, item(Material.DIAMOND, 7));
            f.viewer.openInventory(admin, target, true);
            for (InventoryAction action : InventoryAction.values()) {
                var e = new InventoryClickEvent(admin.getOpenInventory(), InventoryType.SlotType.CONTAINER,
                        0, ClickType.LEFT, action);
                f.viewer.onClick(e);
                assertTrue(e.isCancelled());
            }
            var cancelled = new InventoryClickEvent(admin.getOpenInventory(), InventoryType.SlotType.CONTAINER,
                    0, ClickType.SHIFT_RIGHT, InventoryAction.MOVE_TO_OTHER_INVENTORY);
            cancelled.setCancelled(true);
            f.viewer.onClick(cancelled);
            when(f.permissions.canUse(any(), anyString())).thenReturn(false);
            shift(f, admin);
            assertEquals(7, target.getInventory().getItem(0).getAmount());
            assertNull(admin.getInventory().getItem(0));
            verify(admin, never()).setItemOnCursor(nullable(ItemStack.class));
            f.tick();
            verify(admin, times(2)).closeInventory();
        }
    }

    @Test void hotbarSwapRollsBackARejectedWrite() {
        try (var f = new ViewerFixture()) {
            var target = f.player("Target");
            var admin = f.player("Admin");
            target.getInventory().setItem(0, item(Material.DIAMOND, 7));
            admin.getInventory().setItem(2, item(Material.EMERALD, 2));
            f.viewer.openInventory(admin, target, true);
            var inventory = admin.getInventory();
            doThrow(new IllegalStateException("fixture write rejection")).doNothing()
                    .when(inventory).setItem(eq(2), any(ItemStack.class));
            var e = new InventoryClickEvent(admin.getOpenInventory(), InventoryType.SlotType.CONTAINER,
                    0, ClickType.NUMBER_KEY, InventoryAction.HOTBAR_SWAP, 2);
            f.viewer.onClick(e);
            assertTrue(e.isCancelled());
            assertEquals(item(Material.DIAMOND, 7), target.getInventory().getItem(0));
            assertEquals(item(Material.EMERALD, 2), admin.getInventory().getItem(2));
        }
    }

    @Test void previewSwapRequiresUnchangedSlotsAndIsSingleUse() {
        try (var f = new ViewerFixture(true)) {
            var target = f.player("Target");
            var admin = f.player("Admin");
            target.getInventory().setItem(0, item(Material.DIAMOND, 7));
            admin.getInventory().setItem(2, item(Material.EMERALD, 2));
            f.viewer.openInventory(admin, target, true);
            target.getInventory().setItem(0, item(Material.DIAMOND, 3));
            f.viewer.swap(admin, target, 0, 2);
            assertEquals(item(Material.EMERALD, 2), admin.getInventory().getItem(2));
            f.viewer.openInventory(admin, target, true);
            f.viewer.swap(admin, target, 0, 2);
            f.viewer.swap(admin, target, 0, 2);
            assertEquals(item(Material.DIAMOND, 3), admin.getInventory().getItem(2));
            assertEquals(item(Material.EMERALD, 2), target.getInventory().getItem(0));
        }
    }

    @Test void giveAndRemoveRespectLimitsAndPreserveEquipment() {
        var target = PaperTestSupport.player("Target");
        var inventory = target.getInventory();
        assertEquals(36, PaperAuditCommands.give(target, item(Material.DIAMOND_SWORD, 1), 99));
        for (int i = 0; i < 36; i++) assertEquals(1, inventory.getItem(i).getAmount());
        assertEquals(0, PaperAuditCommands.give(target, item(Material.DIAMOND, 1), 1));
        inventory.setItem(40, item(Material.DIAMOND, 10));
        inventory.setItem(1, item(Material.DIAMOND, 60));
        assertEquals(4, PaperAuditCommands.give(target, item(Material.DIAMOND, 1), 99));
        assertEquals(64, inventory.getItem(1).getAmount());
        assertEquals(64, PaperAuditCommands.remove(target, Material.DIAMOND, 99));
        assertNull(inventory.getItem(1));
        assertEquals(10, inventory.getItem(40).getAmount());
    }
}
