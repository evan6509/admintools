package com.echubbuck.admintools.paper;

import com.echubbuck.admintools.common.PermissionNodes;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.*;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.scheduler.BukkitTask;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class InventoryViewer implements Listener {
    private final PaperAdminToolsPlugin plugin;
    private final Platform platform;
    // Chest sessions exist only on single-threaded servers. Folia has no display
    // inventories that could outlive listener shutdown on another region.
    private final Map<UUID, Session> sessions = new HashMap<>();
    private final Map<UUID, Preview> previews = new ConcurrentHashMap<>();
    private final BukkitTask refreshTask;

    InventoryViewer(PaperAdminToolsPlugin plugin) {
        this.plugin = plugin;
        platform = plugin.platform();
        refreshTask = platform.regionized() ? null
                : Bukkit.getScheduler().runTaskTimer(plugin, this::refreshViews, 1L, 1L);
    }

    void openInventory(Player admin, Player target, boolean edit) {
        if (admin == target || admin.getUniqueId().equals(target.getUniqueId())) {
            admin.sendMessage("You cannot invsee yourself.");
            return;
        }
        open(admin, target, edit, false);
    }

    void openEnderChest(Player admin, Player target) {
        open(admin, target, false, true);
    }

    private boolean allowed(Player admin, boolean edit, boolean ender) {
        if (ender) return plugin.config().getBoolean("enable_ender_chest_viewer", true)
                && plugin.permissions().canUse(admin, PermissionNodes.ENDERSEE);
        return plugin.config().getBoolean("enable_inventory_viewer", true)
                && (plugin.permissions().canUse(admin, PermissionNodes.INVSEE_EDIT)
                    || !edit && plugin.permissions().canUse(admin, PermissionNodes.INVSEE));
    }

    private void open(Player admin, Player target, boolean edit, boolean ender) {
        if (!platform.live(admin) || !allowed(admin, edit, ender)) return;
        if (platform.regionized()) {
            previews.remove(admin.getUniqueId());
            if (edit) {
                if (!canEdit(admin, target)) {
                    admin.sendMessage("Editing requires two live survival/adventure players in the same region.");
                    return;
                }
                previews.put(admin.getUniqueId(), new Preview(target, storage(target), storage(admin), System.nanoTime()));
                admin.sendMessage(describe(target, false));
                admin.sendMessage("Within 30 seconds: /invsee " + target.getName() + " edit <target-slot> <your-slot> (0-35)");
                log(admin, "INVSEE_EDIT_OPEN", target.getName());
            } else {
                // Only immutable strings leave the target's owning callback.
                platform.player(target, () -> {
                    String message = describe(target, ender);
                    String name = target.getName();
                    platform.player(admin, () -> {
                        if (!allowed(admin, false, ender)) return;
                        admin.sendMessage(message);
                        log(admin, ender ? "ENDERSEE_OPEN" : "INVSEE_OPEN", name);
                    }, () -> {});
                }, () -> {});
            }
            return;
        }
        if (!platform.live(target)) return;
        if (edit && !canEdit(admin, target)) {
            admin.sendMessage("Both players must be in survival or adventure mode to edit.");
            return;
        }
        String title = (ender ? "Ender: " : "Inventory: ") + target.getName() + (edit ? " [EDIT]" : "");
        var session = new Session(target, edit, ender);
        session.view = Bukkit.createInventory(session, ender ? 27 : 36, title);
        session.refresh();
        admin.closeInventory();
        sessions.put(admin.getUniqueId(), session);
        admin.openInventory(session.view);
        if (!session.view.equals(admin.getOpenInventory().getTopInventory())) {
            sessions.remove(admin.getUniqueId(), session);
            session.view.clear();
            return;
        }
        if (edit) admin.sendMessage("Shift-click into an empty slot, or use a number key to swap with your hotbar.");
        log(admin, ender ? "ENDERSEE_OPEN" : edit ? "INVSEE_EDIT_OPEN" : "INVSEE_OPEN", target.getName());
    }

    private static ItemStack[] storage(Player player) {
        ItemStack[] items = new ItemStack[36];
        for (int i = 0; i < items.length; i++) items[i] = copy(player.getInventory().getItem(i));
        return items;
    }

    private static String describe(Player target, boolean ender) {
        var inventory = ender ? target.getEnderChest() : target.getInventory();
        var text = new StringBuilder(ender ? "Ender chest of " : "Inventory of ").append(target.getName());
        for (int slot = 0; slot < (ender ? 27 : 36); slot++) {
            ItemStack item = inventory.getItem(slot);
            if (!empty(item)) text.append(" | ").append(slot).append(' ').append(item.getType())
                    .append(" x").append(item.getAmount());
        }
        return text.toString();
    }

    void swap(Player admin, Player target, int theirs, int mine) {
        Preview preview = previews.remove(admin.getUniqueId());
        if (preview == null || preview.target != target || !slot(theirs) || !slot(mine)
                || System.nanoTime() - preview.time > 30_000_000_000L || !canEdit(admin, target)
                || !exchange(admin, target, theirs, mine, preview.theirs[theirs], preview.mine[mine])) {
            admin.sendMessage("Swap refused. Check slots and region, then reopen /invsee <player> edit on Folia.");
            return;
        }
        admin.sendMessage("Slots exchanged.");
    }

    private boolean canEdit(Player admin, Player target) {
        return admin != target && platform.live(admin) && platform.live(target)
                && allowed(admin, true, false) && ordinary(admin) && ordinary(target);
    }

    private static boolean ordinary(Player player) {
        return player.getGameMode() == GameMode.SURVIVAL || player.getGameMode() == GameMode.ADVENTURE;
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onClick(InventoryClickEvent event) {
        if (platform.regionized() || !(event.getView().getTopInventory().getHolder() instanceof Session session)) return;
        boolean cancelled = event.isCancelled();
        event.setCancelled(true);
        if (cancelled || !session.edit || !(event.getWhoClicked() instanceof Player admin)
                || sessions.get(admin.getUniqueId()) != session || !canEdit(admin, session.target)
                || !empty(admin.getItemOnCursor())) return;
        int raw = event.getRawSlot();
        if (raw < 0 || raw >= 72) return;
        int theirs;
        int mine;
        var inventory = admin.getInventory();
        if (event.getAction() == InventoryAction.HOTBAR_SWAP && event.getClick() == ClickType.NUMBER_KEY
                && raw < 36 && event.getHotbarButton() >= 0 && event.getHotbarButton() < 9) {
            theirs = raw;
            mine = event.getHotbarButton();
        } else if (event.getAction() == InventoryAction.MOVE_TO_OTHER_INVENTORY && event.isShiftClick()) {
            theirs = raw < 36 ? raw : firstEmpty(session.view);
            mine = raw < 36 ? firstEmpty(inventory) : event.getSlot();
            if (!slot(theirs) || !slot(mine)) return;
            if (raw < 36 ? empty(session.view.getItem(theirs)) : empty(inventory.getItem(mine))) return;
        } else return;
        exchange(admin, session.target, theirs, mine, copy(session.view.getItem(theirs)), copy(inventory.getItem(mine)));
        refreshViews();
    }

    private static boolean slot(int index) { return index >= 0 && index < 36; }

    private static int firstEmpty(Inventory inventory) {
        for (int i = 0; i < 36; i++) if (empty(inventory.getItem(i))) return i;
        return -1;
    }

    // A single owning thread, two live slots, no cursor, no deferred writeback.
    private boolean exchange(Player admin, Player target, int theirs, int mine, ItemStack a, ItemStack b) {
        var left = target.getInventory();
        var right = admin.getInventory();
        if (Objects.equals(a, b) || !fits(a, right) || !fits(b, left)
                || !Objects.equals(a, copy(left.getItem(theirs))) || !Objects.equals(b, copy(right.getItem(mine)))) return false;
        try {
            left.setItem(theirs, copy(b));
            right.setItem(mine, copy(a));
            if (!Objects.equals(b, copy(left.getItem(theirs))) || !Objects.equals(a, copy(right.getItem(mine)))) {
                throw new IllegalStateException("Slot write rejected");
            }
        } catch (RuntimeException failure) {
            plugin.getLogger().severe("Inventory swap failed, restoring slots: " + failure);
            try { left.setItem(theirs, copy(a)); }
            finally { right.setItem(mine, copy(b)); }
            return false;
        }
        plugin.actionLogger().log(admin.getName(), "INVSEE_EDIT", target.getName(),
                "target[" + theirs + "]=" + summary(a) + " admin[" + mine + "]=" + summary(b));
        plugin.itemTracker().observe(target, admin);
        return true;
    }

    private static String summary(ItemStack item) {
        return item == null ? "empty" : item.getType() + "x" + item.getAmount();
    }

    private static boolean fits(ItemStack item, Inventory inventory) {
        return item == null || item.getAmount() <= Math.min(inventory.getMaxStackSize(), item.getMaxStackSize());
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onDrag(InventoryDragEvent event) {
        if (!platform.regionized() && event.getView().getTopInventory().getHolder() instanceof Session) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onClose(InventoryCloseEvent event) {
        if (!platform.regionized() && event.getView().getTopInventory().getHolder() instanceof Session session) {
            sessions.remove(event.getPlayer().getUniqueId(), session);
            session.view.clear();
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        var player = event.getPlayer();
        previews.remove(player.getUniqueId());
        previews.values().removeIf(preview -> preview.target == player);
        if (!platform.regionized()) {
            Session old = sessions.remove(player.getUniqueId());
            if (old != null) old.view.clear();
            for (var entry : List.copyOf(sessions.entrySet())) {
                if (entry.getValue().target == player) dismiss(entry.getKey(), entry.getValue());
            }
        }
    }

    private void refreshViews() {
        for (var entry : List.copyOf(sessions.entrySet())) {
            Player admin = Bukkit.getPlayer(entry.getKey());
            Session session = entry.getValue();
            if (admin == null || !platform.live(admin) || !platform.live(session.target)
                    || !allowed(admin, session.edit, session.ender)
                    || !session.view.equals(admin.getOpenInventory().getTopInventory())) {
                dismiss(entry.getKey(), session);
            } else session.refresh();
        }
    }

    private void dismiss(UUID id, Session session) {
        if (!sessions.remove(id, session)) return;
        session.view.clear();
        Player viewer = Bukkit.getPlayer(id);
        if (viewer != null && session.view.equals(viewer.getOpenInventory().getTopInventory())) viewer.closeInventory();
    }

    void close() {
        if (refreshTask != null) refreshTask.cancel();
        previews.clear();
        for (var entry : List.copyOf(sessions.entrySet())) dismiss(entry.getKey(), entry.getValue());
    }

    private void log(Player admin, String action, String name) {
        plugin.actionLogger().log(admin.getName(), action, name, "success");
    }

    private static boolean empty(ItemStack item) {
        return item == null || item.getAmount() <= 0 || item.getType() == org.bukkit.Material.AIR;
    }

    private static ItemStack copy(ItemStack item) { return empty(item) ? null : item.clone(); }

    private record Preview(Player target, ItemStack[] theirs, ItemStack[] mine, long time) {}

    private static final class Session implements InventoryHolder {
        final Player target;
        final boolean edit;
        final boolean ender;
        Inventory view;

        Session(Player target, boolean edit, boolean ender) {
            this.target = target;
            this.edit = edit;
            this.ender = ender;
        }

        @Override public Inventory getInventory() { return view; }

        void refresh() {
            Inventory inventory = ender ? target.getEnderChest() : target.getInventory();
            for (int slot = 0; slot < view.getSize(); slot++) view.setItem(slot, copy(inventory.getItem(slot)));
        }
    }
}
