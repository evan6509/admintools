package com.echubbuck.admintools.identity;

import com.echubbuck.admintools.container.ContainerAuditTracker;
import com.echubbuck.admintools.common.ItemAction;
import com.echubbuck.admintools.common.ItemMovementEvent;
import com.echubbuck.admintools.common.ItemLedger;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

import java.util.*;

public class ItemMovementTracker {
    private final ItemIdentityManager identityManager;
    private final ItemLedger ledger;
    private final ItemDuplicateDetector duplicateDetector;
    private final ContainerAuditTracker containers;
    private final Map<UUID, Map<String, ItemStack>> previous = new HashMap<>();
    private final Set<String> external = new HashSet<>();
    private final Map<String, Integer> placements = new HashMap<>();
    private final Map<String, Integer> consumed = new HashMap<>();
    private int ticks;

    public ItemMovementTracker(ItemIdentityManager identities, ItemDuplicateDetector detector) {
        this(identities, detector, null);
    }

    public ItemMovementTracker(ItemIdentityManager identities, ItemDuplicateDetector detector,
                               ContainerAuditTracker containers) {
        identityManager = identities;
        ledger = identities.ledger();
        duplicateDetector = detector;
        this.containers = containers;
    }

    public ItemIdentityManager identityManager() { return identityManager; }
    public void noteSinkDrop(String uid) { external.add(uid); }
    public void noteSinkPickup(String uid) { external.add(uid); }
    public void noteAdminMove(String uid) { external.add(uid); }
    public void notePlace(String uid) { placements.merge(uid, 1, Integer::sum); }
    public void noteConsumption(String uid, int count) { consumed.merge(uid, count, Integer::sum); }
    public void forgetPlayer(UUID uuid) { previous.remove(uuid); }

    private Map<String, ItemStack> snapshot(ServerPlayer player) {
        Map<String, ItemStack> stacks = new HashMap<>();
        for (net.minecraft.world.Container inventory : List.of(player.getInventory(), player.getEnderChestInventory())) {
            for (int i = 0; i < inventory.getContainerSize(); i++) add(player, stacks, inventory.getItem(i));
        }
        add(player, stacks, player.containerMenu.getCarried());
        return stacks;
    }

    private void add(ServerPlayer player, Map<String, ItemStack> stacks, ItemStack stack) {
        if (stack.isEmpty()) return;
        String uid = identityManager.ensureIdentity(stack, "UNKNOWN", player.getUUID(), player.getScoreboardName()).toString();
        ItemStack existing = stacks.get(uid);
        if (existing == null) stacks.put(uid, stack.copy());
        else existing.grow(stack.getCount());
    }

    private void observe(String name, String uid, ItemStack stack) {
        var entry = ledger.entry(uid);
        if (entry != null && !"ACTIVE".equals(entry.status)) {
            System.err.println("[AdminTools] Live UID " + uid + " conflicts with " + entry.status);
            ledger.setStatus(uid, "ACTIVE");
        }
        ledger.updateCount(uid, stack.getCount());
        ledger.setOwnerLocation(uid, name, ItemIdentityManager.ownerKey(name));
    }

    public void baselinePlayer(ServerPlayer player) {
        var stacks = snapshot(player);
        stacks.forEach((uid, stack) -> observe(player.getScoreboardName(), uid, stack));
        previous.put(player.getUUID(), stacks);
    }

    public void onServerTick(MinecraftServer server) {
        var players = server.getPlayerList().getPlayers();
        scanPlayers(players);
        if (++ticks % 100 == 0) duplicateDetector.scanPlayers(players);
        if (ticks % 600 == 0) ledger.saveIfDirty();
    }

    private record Change(ServerPlayer player, String uid, ItemStack stack, int delta, boolean retained) {
        String name() { return player.getScoreboardName(); }
        String item() { return ItemIdentityManager.itemId(stack); }
    }

    public void scanPlayers(List<ServerPlayer> players) {
        if (containers != null) containers.sampleOpen();
        Map<String, List<Change>> changes = new HashMap<>();
        Set<String> live = new HashSet<>();
        List<Runnable> observations = new ArrayList<>();
        for (var player : players) {
            var current = snapshot(player);
            var before = previous.put(player.getUUID(), current);
            live.addAll(current.keySet());
            if (before == null) before = Map.of();
            Set<String> ids = new HashSet<>(before.keySet());
            ids.addAll(current.keySet());
            for (String uid : ids) {
                ItemStack old = before.getOrDefault(uid, ItemStack.EMPTY);
                ItemStack now = current.getOrDefault(uid, ItemStack.EMPTY);
                int delta = now.getCount() - old.getCount();
                if (!now.isEmpty() && (delta != 0 || external.contains(uid)))
                    observations.add(() -> observe(player.getScoreboardName(), uid, now));
                if (delta == 0 || external.contains(uid)) continue;
                if (containers != null) delta = containers.residual(player.getUUID(), uid, delta);
                if (delta == 0) continue;
                if (delta < 0) {
                    int placed = Math.min(-delta, placements.getOrDefault(uid, 0));
                    int used = Math.min(-delta - placed, Math.max(0, consumed.getOrDefault(uid, 0) - placed));
                    if (used > 0) ledger.recordEvent(ItemMovementEvent.of(uid, ItemAction.CONSUMED,
                            ItemIdentityManager.itemId(old), used, player.getScoreboardName(),
                            player.getScoreboardName(), "consumed", "consumed"));
                    delta += placed + used;
                    if (delta == 0 && now.isEmpty()) {
                        ledger.updateCount(uid, 0);
                        ledger.setStatus(uid, "CONSUMED");
                        ledger.setOwnerLocation(uid, null, placed > 0 ? "placed" : "consumed");
                    }
                    delta += Math.min(-delta, identityManager.splitAmount(uid));
                    if (delta == 0) continue;
                }
                changes.computeIfAbsent(uid, ignored -> new ArrayList<>()).add(new Change(player, uid,
                        delta < 0 ? old : now, delta, !old.isEmpty() && !now.isEmpty()));
            }
        }
        // Reserve direct UID transfers and observed menu slots before inferring merges.
        Map<ServerPlayer, List<Change>> residual = new HashMap<>();
        for (var group : changes.values()) {
            if (group.size() == 2 && group.getFirst().delta == -group.getLast().delta) {
                Change from = group.getFirst().delta < 0 ? group.getFirst() : group.getLast();
                Change to = from == group.getFirst() ? group.getLast() : group.getFirst();
                ledger.recordEvent(ItemMovementEvent.of(from.uid, ItemAction.TRANSFER, from.item(),
                        to.delta, from.name(), from.name(), to.name(), ItemIdentityManager.ownerKey(to.name())));
                continue;
            }
            for (Change c : group) {
                if (c.delta < 0 && !c.retained && !live.contains(c.uid) && inMenu(c)) {
                    ledger.setOwnerLocation(c.uid, "container", "container");
                    ledger.recordEvent(ItemMovementEvent.of(c.uid, ItemAction.CONTAINER_DEPOSIT,
                            c.item(), -c.delta, c.name(), c.name(), "container", "container"));
                } else residual.computeIfAbsent(c.player, ignored -> new ArrayList<>()).add(c);
            }
        }
        for (var group : residual.values()) classify(group, live);
        // Read persisted ownership before publishing any arrivals, independent of iteration order.
        observations.forEach(Runnable::run);
        external.clear();
        placements.clear();
        consumed.clear();
        identityManager.clearSplits();
        if (containers != null) containers.endTick();
    }

    private boolean inMenu(Change c) {
        var menu = c.player.containerMenu;
        if (menu == c.player.inventoryMenu || menu instanceof com.echubbuck.admintools.gui.InvSeeScreenHandler
                || menu instanceof com.echubbuck.admintools.gui.EnderSeeScreenHandler) return false;
        for (var slot : menu.slots) {
            if (slot.container == c.player.getInventory()) continue;
            UUID uid = identityManager.getIdentity(slot.getItem());
            if (uid != null && c.uid.equals(uid.toString())) return true;
        }
        return false;
    }

    private static boolean compatible(Change loss, Change gain) {
        return !loss.retained && loss.delta < 0 && gain.retained && gain.delta == -loss.delta
                && ItemStack.isSameItemSameComponents(loss.stack, gain.stack);
    }

    private void classify(List<Change> group, Set<String> live) {
        for (Change c : group) {
            var entry = ledger.entry(c.uid);
            if (c.delta > 0) {
                if (c.retained) continue;
                boolean withdrawal = entry != null && "container".equals(entry.currentOwner);
                if (!withdrawal && entry != null && "SPLIT".equals(entry.creationSource)) continue;
                ledger.recordEvent(ItemMovementEvent.of(c.uid, withdrawal ? ItemAction.CONTAINER_WITHDRAWAL
                        : ItemAction.UNKNOWN, c.item(), c.delta, c.name(), withdrawal ? "container" : null,
                        c.name(), ItemIdentityManager.ownerKey(c.name())));
                continue;
            }
            if (!c.retained && live.contains(c.uid)) continue;
            var matches = group.stream().filter(gain -> compatible(c, gain)).toList();
            if (matches.size() == 1 && group.stream().filter(loss -> compatible(loss, matches.getFirst())).count() == 1) {
                String target = matches.getFirst().uid;
                ledger.addParent(target, c.uid);
                ledger.setStatus(c.uid, "MERGED");
                ledger.updateCount(c.uid, 0);
                ledger.recordEvent(ItemMovementEvent.of(c.uid, ItemAction.MERGE, c.item(), -c.delta,
                        c.name(), c.uid, target, ItemIdentityManager.ownerKey(c.name())));
            } else {
                if (!c.retained) ledger.setOwnerLocation(c.uid, "unknown", "unknown");
                ledger.recordEvent(ItemMovementEvent.of(c.uid, ItemAction.UNKNOWN, c.item(), -c.delta,
                        c.name(), c.name(), null, "unknown"));
            }
        }
    }
}
