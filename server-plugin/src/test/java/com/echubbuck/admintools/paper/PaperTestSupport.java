package com.echubbuck.admintools.paper;

import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.persistence.PersistentDataContainer;

import org.bukkit.inventory.meta.ItemMeta;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;


import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** In-memory API doubles: no Paper server behavior is claimed by these tests. */
final class PaperTestSupport {
    static Player player(String name) {
        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        when(player.getName()).thenReturn(name);
        when(player.isOnline()).thenReturn(true);
        when(player.getGameMode()).thenReturn(org.bukkit.GameMode.SURVIVAL);
        PlayerInventory storage = inventory(PlayerInventory.class, 41);
        Inventory ender = inventory(Inventory.class, 27);
        when(player.getInventory()).thenReturn(storage);
        when(player.getEnderChest()).thenReturn(ender);
        return player;
    }

    static <T extends Inventory> T inventory(Class<T> type, int size) {
        T inventory = mock(type);
        ItemStack[] items = new ItemStack[size];
        when(inventory.getSize()).thenReturn(size);
        when(inventory.getMaxStackSize()).thenReturn(64);
        when(inventory.getItem(anyInt())).thenAnswer(call -> items[call.getArgument(0)]);
        doAnswer(call -> {
            items[call.getArgument(0)] = copy(call.getArgument(1));
            return null;
        }).when(inventory).setItem(anyInt(), nullable(ItemStack.class));
        when(inventory.getContents()).thenAnswer(call -> items.clone());
        if (inventory instanceof PlayerInventory storage) {
            when(storage.getStorageContents()).thenAnswer(call -> java.util.Arrays.copyOf(items, 36));
            doAnswer(call -> {
                ItemStack[] contents = call.getArgument(0);
                for (int i = 0; i < 36; i++) items[i] = copy(contents[i]);
                return null;
            }).when(storage).setStorageContents(any(ItemStack[].class));
        } else {
            when(inventory.getStorageContents()).thenAnswer(call -> items.clone());
        }
        return inventory;
    }

    static ItemStack copy(ItemStack item) { return item == null ? null : item.clone(); }
    static ItemStack item(Material type, int amount) { return new Stack(type, amount, new HashMap<>()); }

    private static final class Stack extends ItemStack {
        private final Material material;
        private int amount;
        private final Map<NamespacedKey, String> values;


        Stack(Material material, int amount, Map<NamespacedKey, String> values) {
            this.material = material;
            this.amount = amount;
            this.values = values;
        }

        @Override public ItemMeta getItemMeta() {
            if (getMaxStackSize() != 1) return null;
            var meta = mock(ItemMeta.class);
            var pdc = mock(PersistentDataContainer.class);
            var data = new HashMap<>(values);
            when(meta.getPersistentDataContainer()).thenReturn(pdc);
            when(meta.getAsString()).thenAnswer(call -> data.toString());
            when(pdc.has(any(), any())).thenAnswer(call -> data.containsKey(call.getArgument(0)));
            when(pdc.get(any(), any())).thenAnswer(call -> data.get(call.getArgument(0)));
            doAnswer(call -> { data.put(call.getArgument(0), call.getArgument(2)); return null; })
                    .when(pdc).set(any(), any(), any());
            doAnswer(call -> { data.remove(call.getArgument(0)); return null; }).when(pdc).remove(any());
            return meta;
        }

        @Override public boolean setItemMeta(ItemMeta meta) {
            var key = NamespacedKey.fromString("admintools:uid");
            values.put(key, meta.getPersistentDataContainer().get(key, org.bukkit.persistence.PersistentDataType.STRING));
            return true;
        }
        @Override public Material getType() { return material; }
        @Override public int getAmount() { return amount; }
        @Override public void setAmount(int amount) { this.amount = amount; }
        @Override public int getMaxStackSize() { return material == Material.DIAMOND_SWORD ? 1 : 64; }
        @Override public Stack clone() { return new Stack(material, amount, new HashMap<>(values)); }
        @Override public boolean isSimilar(ItemStack other) {
            return other instanceof Stack stack && material == stack.material && values.equals(stack.values);
        }
        @Override public boolean equals(Object other) {
            return other instanceof ItemStack stack && amount == stack.getAmount() && isSimilar(stack);
        }
        @Override public int hashCode() { return material.hashCode() * 31 + amount; }
    }
}
