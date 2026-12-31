package com.echubbuck.admintools.paper;

import com.echubbuck.admintools.common.ItemAction;
import com.echubbuck.admintools.common.ItemIdentity;
import com.echubbuck.admintools.common.ItemLedger;
import com.echubbuck.admintools.common.ItemMovementEvent;
import com.google.gson.Gson;
import com.echubbuck.admintools.common.AuditFiles;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.event.Listener;
import org.bukkit.event.EventHandler;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.GameMode;

import java.lang.reflect.Type;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Paper-safe identity observation. Non-stackable items carry a durable PDC UID;
 * stackable items use persisted slot observations so their vanilla stacking rules remain unchanged.
 */
public final class PaperItemTracker implements Listener {
    private static final Path STATE_PATH = Path.of("config", "admintools", "paper_item_locations.json");

    private final ItemLedger ledger;
    private final Path statePath;
    private static final NamespacedKey UID_KEY = NamespacedKey.fromString("admintools:uid");
    private final Gson gson = new GsonBuilder().setPrettyPrinting().create();
    private final Map<String, Observed> previous = new LinkedHashMap<>();
    private final Map<String, PendingAction> pendingActions = new HashMap<>();
    private final Map<UUID, Set<String>> byPlayer = new HashMap<>();
    private final Map<String, Set<String>> byUid = new HashMap<>();
    private final Map<String, String> reported = new HashMap<>();
    private final Map<String, Set<UUID>> awaiting = new HashMap<>();
    private final Map<String, String> candidates = new HashMap<>();
    private final Map<String, ItemStack> cached = new HashMap<>();
    private boolean stateDirty;
    private final Map<UUID, Boolean> creative = new HashMap<>();
    private boolean closed;
    private boolean detectCreative;

    public PaperItemTracker(ItemLedger ledger) {
        this(ledger, STATE_PATH);
    }

    PaperItemTracker(ItemLedger ledger, Path statePath) {
        this.statePath = statePath;
        this.ledger = ledger;
        loadState();
    }

    public synchronized void setDetectCreative(boolean detectCreative) {
        this.detectCreative = detectCreative;
    }

    synchronized void noteAdminAction(Player player, String itemId, ItemAction action, String actor) {
        pendingActions.put(player.getUniqueId() + "|" + itemId, new PendingAction(action, actor));
    }

    // One writer for all location changes, attribution, durable logs and checkpoints.
    // Only players owned by this callback may be sampled or matched as departures.
    synchronized void scanNow() {
        scan(Bukkit.getOnlinePlayers().stream().filter(p -> p.isOnline() && !p.isDead()).toList());
    }

    synchronized void observe(Player... players) {
        scan(List.of(players));
    }

    @EventHandler
    public synchronized void onQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        creative.remove(id);
        for (String key : byPlayer.getOrDefault(id, Set.of())) {
            cached.remove(key);
            String uid = previous.get(key).uid();
            reported.remove(uid);
            awaiting.remove(uid);
            candidates.remove(uid);
        }
    }

    synchronized void flush() {
        if (closed) return;
        if (ledger.saveIfDirty() && stateDirty) saveState();
    }

    synchronized void close() {
        flush();
        closed = true;
    }

    private void scan(List<? extends Player> players) {
        try {
            if (!closed) reconcile(players);
        } finally {
            // Never carry a command attribution into an unrelated later scan.
            pendingActions.clear();
        }
    }

    private void reconcile(List<? extends Player> players) {
        Set<UUID> onlinePlayers = new HashSet<>();
        Map<String, RawStack> raw = new LinkedHashMap<>();
        for (Player player : players) {
            onlinePlayers.add(player.getUniqueId());
            creative.put(player.getUniqueId(), player.getGameMode() == GameMode.CREATIVE);
            collectInventory(raw, player, player.getInventory(), "inventory", 36);
            collectInventory(raw, player, player.getEnderChest(), "ender", 27);
        }
        // Only sampled owners participate in matching. Offline and foreign rows stay untouched.
        Map<String, Observed> sampled = new LinkedHashMap<>();
        for (UUID owner : onlinePlayers)
            for (String key : byPlayer.getOrDefault(owner, Set.of())) sampled.put(key, previous.get(key));
        Map<String, Observed> next = new LinkedHashMap<>();
        Set<String> consumedOldLocations = new HashSet<>();

        // Preserve identities that are still in the same slot with the same item metadata.
        for (var entry : raw.entrySet()) {
            Observed old = previous.get(entry.getKey());
            RawStack current = entry.getValue();
            if (old == null || !old.itemId().equals(current.itemId())) continue;
            // The original Paper adapter hashed Paper-only binary serialization.
            // Migrate those observations once by slot and material, still honoring PDC.
            if (old.fingerprint().startsWith("meta:") && !old.fingerprint().equals(current.fingerprint())) continue;
            if (current.unchanged() && old.owner().equals(current.owner())) {
                next.put(entry.getKey(), old);
                consumedOldLocations.add(entry.getKey());
                continue;
            }
            String embedded = embeddedUid(current.stack());
            if (embedded != null && !embedded.equals(old.uid())) continue;
            Observed retained = current.observe(old.uid());
            next.put(entry.getKey(), retained);
            consumedOldLocations.add(entry.getKey());
            ensureLedger(old.uid(), current, entry.getKey());
            if (current.stack().getMaxStackSize() == 1 && embedded == null) setEmbeddedUid(current, old.uid());
            if (old.count() != current.count()) {
                ledger.updateCount(old.uid(), current.count());
                int delta = current.count() - old.count();
                PendingAction pending = pending(current.playerUuid(), current.itemId());
                boolean adminChange = pending != null && (delta > 0 && pending.action() == ItemAction.ADMIN_GIVE
                        || delta < 0 && pending.action() == ItemAction.ADMIN_REMOVE);
                ItemAction action = adminChange ? pending.action() : ItemAction.UNKNOWN;
                ledger.recordEvent(ItemMovementEvent.of(old.uid(), action, current.itemId(), Math.abs(delta),
                        adminChange ? pending.actor() : current.owner(),
                        adminChange && delta > 0 ? null : current.owner(),
                        adminChange && delta < 0 ? "removed" : current.owner(), entry.getKey()));
            }
        }

        // Correlate newly occupied slots with departures, preferring an embedded UID.
        for (var entry : raw.entrySet()) {
            if (next.containsKey(entry.getKey())) continue;
            RawStack current = entry.getValue();
            String uid = embeddedUid(current.stack());
            Map.Entry<String, Observed> moved = findDeparture(current, uid, consumedOldLocations, sampled);
            if (moved != null) {
                uid = moved.getValue().uid();
                consumedOldLocations.add(moved.getKey());
            }
            if (uid == null && !previous.containsKey(entry.getKey())) {
                uid = recoverAtLocation(entry.getKey(), current);
            }
            if (uid == null) uid = UUID.randomUUID().toString();

            ensureLedger(uid, current, entry.getKey());
            if (current.stack().getMaxStackSize() == 1 && embeddedUid(current.stack()) == null) {
                setEmbeddedUid(current, uid);
            }
            next.put(entry.getKey(), current.observe(uid));

            PendingAction pending = pending(current.playerUuid(), current.itemId());
            if (pending != null && pending.action() != ItemAction.ADMIN_GIVE) pending = null;
            ItemAction action = pending != null ? pending.action()
                    : moved != null ? ItemAction.TRANSFER : ItemAction.UNKNOWN;
            String actor = pending != null ? pending.actor() : current.owner();
            String from = moved == null ? null : moved.getKey();
            ledger.recordEvent(ItemMovementEvent.of(uid, action, current.itemId(), current.count(),
                    actor, from, current.owner(), entry.getKey()));
        }

        // Anything left behind disappeared from an observed player inventory.
        for (var entry : sampled.entrySet()) {
            if (consumedOldLocations.contains(entry.getKey())) continue;
            Observed old = entry.getValue();
            PendingAction pending = pending(old.playerUuid(), old.itemId());
            if (pending != null && pending.action() != ItemAction.ADMIN_REMOVE) pending = null;
            ItemAction action = pending != null ? pending.action() : ItemAction.UNKNOWN;
            String actor = pending != null ? pending.actor() : old.owner();
            String destination = action == ItemAction.ADMIN_REMOVE ? "removed" : "unknown";
            // A second region may already have seen this PDC identity arrive.
            var known = ledger.entry(old.uid());
            if (known != null && !entry.getKey().equals(known.currentLocation)) continue;
            ledger.setOwnerLocation(old.uid(), destination, destination);
            if (action == ItemAction.ADMIN_REMOVE) {
                ledger.setStatus(old.uid(), "REMOVED");
                ledger.updateCount(old.uid(), 0);
            }
            ledger.recordEvent(ItemMovementEvent.of(old.uid(), action, old.itemId(), old.count(),
                    actor, old.owner(), destination, entry.getKey()));
        }

        Set<String> touched = new HashSet<>();
        sampled.forEach((key, old) -> {
            touched.add(old.uid());
            if (old.equals(next.get(key))) return;
            stateDirty = true;
            previous.remove(key);
            if (!next.containsKey(key)) cached.remove(key);
            removeIndex(byUid, old.uid(), key);
            removeIndex(byPlayer, old.playerUuid(), key);
        });
        next.forEach((key, value) -> {
            touched.add(value.uid());
            if (!previous.containsKey(key)) {
                stateDirty = true;
                put(key, value);
            }
        });
        for (String uid : touched) detectDuplicate(uid, onlinePlayers);
    }

    private static <K> void removeIndex(Map<K, Set<String>> index, K owner, String location) {
        var keys = index.get(owner);
        keys.remove(location);
        if (keys.isEmpty()) index.remove(owner);
    }

    private void put(String key, Observed value) {
        previous.put(key, value);
        byPlayer.computeIfAbsent(value.playerUuid(), ignored -> new HashSet<>()).add(key);
        byUid.computeIfAbsent(value.uid(), ignored -> new HashSet<>()).add(key);
    }

    private void collectInventory(Map<String, RawStack> out, Player player, Inventory inventory,
                                  String kind, int slots) {
        for (int slot = 0; slot < Math.min(slots, inventory.getSize()); slot++) {
            ItemStack stack = inventory.getItem(slot);
            if (stack == null || stack.getAmount() <= 0 || stack.getType() == org.bukkit.Material.AIR) continue;
            String location = "paper:player:" + player.getUniqueId() + ":" + kind + ":" + slot;
            ItemStack last = cached.get(location);
            var old = previous.get(location);
            String digest;
            boolean unchanged = old != null && stack.equals(last);
            if (unchanged) digest = old.fingerprint();
            else {
                digest = fingerprint(stack);
                cached.put(location, stack.clone());
            }
            out.put(location, new RawStack(player.getUniqueId(), player.getName(), itemId(stack),
                    stack.getAmount(), digest, stack, inventory, slot, unchanged));
        }
    }

    private Map.Entry<String, Observed> findDeparture(RawStack current, String embedded,
                                                       Set<String> consumed, Map<String, Observed> sampled) {
        for (var entry : sampled.entrySet()) {
            if (consumed.contains(entry.getKey())) continue;
            Observed old = entry.getValue();
            if (embedded != null && embedded.equals(old.uid())) return entry;
            if (embedded == null && old.fingerprint().equals(current.fingerprint())
                    && old.count() == current.count()) return entry;
        }
        return null;
    }

    private String recoverAtLocation(String location, RawStack current) {
        return ledger.recoverAtLocation(location, current.itemId());
    }

    private void ensureLedger(String uid, RawStack stack, String location) {
        if (!ledger.has(uid)) {
            ItemIdentity identity = ItemIdentity.create(UUID.fromString(uid), "PAPER_OBSERVE", stack.playerUuid());
            ledger.registerIdentity(identity, stack.itemId(), stack.count(), stack.owner(), location);
            ledger.setCreatorName(uid, stack.owner());
        } else {
            var entry = ledger.entry(uid);
            if (entry != null && !"ACTIVE".equals(entry.status)) ledger.setStatus(uid, "ACTIVE");
            ledger.updateCount(uid, stack.count());
            ledger.setOwnerLocation(uid, stack.owner(), location);
        }
    }

    private PendingAction pending(UUID playerUuid, String itemId) {
        return pendingActions.get(playerUuid + "|" + itemId);
    }

    private void detectDuplicate(String uid, Set<UUID> sampled) {
        var keys = byUid.getOrDefault(uid, Set.of());
        if (keys.size() < 2) {
            reported.remove(uid);
            awaiting.remove(uid);
            candidates.remove(uid);
            return;
        }
        List<String> found = new ArrayList<>();
        Set<UUID> owners = new HashSet<>();
        if (keys.size() >= 2) for (String key : keys) {
            UUID owner = previous.get(key).playerUuid();
            Boolean mode = creative.get(owner);
            if (mode == null || !detectCreative && mode) continue;
            found.add(key);
            owners.add(owner);
        }
        if (found.size() < 2) {
            awaiting.remove(uid);
            candidates.remove(uid);
            reported.remove(uid);
            return;
        }
        // A destination may have sampled before the source region noticed departure.
        found.sort(String::compareTo);
        String signature = String.join(",", found);
        if (!signature.equals(candidates.put(uid, signature))) awaiting.put(uid, new HashSet<>(owners));
        var stale = awaiting.get(uid);
        stale.retainAll(owners);
        stale.removeAll(sampled);
        if (!stale.isEmpty()) return;
        if (signature.equals(reported.put(uid, signature))) return;
        Observed sample = previous.get(found.getFirst());
        ItemMovementEvent event = ItemMovementEvent.of(uid, ItemAction.DUPLICATE_DETECTED,
                sample.itemId(), sample.count(), null, found.getFirst(), found.getLast(), signature);
        ledger.recordEvent(event);
        ledger.recordDuplicate(event);
        Bukkit.getLogger().warning("[AdminTools] Duplicate item UID " + uid + " at " + found);
    }

    private String embeddedUid(ItemStack stack) {
        if (stack.getMaxStackSize() != 1) return null;
        var meta = stack.getItemMeta();
        if (meta == null || !meta.getPersistentDataContainer().has(UID_KEY, PersistentDataType.STRING)) return null;
        String value = meta.getPersistentDataContainer().get(UID_KEY, PersistentDataType.STRING);
        if (value == null) return null;
        try {
            return UUID.fromString(value).toString();
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private void setEmbeddedUid(RawStack raw, String uid) {
        ItemStack tagged = raw.stack().clone();
        var meta = tagged.getItemMeta();
        if (meta == null) return;
        meta.getPersistentDataContainer().set(UID_KEY, PersistentDataType.STRING, uid);
        if (tagged.setItemMeta(meta)) raw.inventory().setItem(raw.slot(), tagged);
    }

    private static String itemId(ItemStack stack) {
        return stack.getType().getKey().toString();
    }

    private String fingerprint(ItemStack stack) {
        var meta = stack.getItemMeta();
        if (meta != null) meta.getPersistentDataContainer().remove(UID_KEY);
        String value = itemId(stack) + "|" + (meta == null ? "" : meta.getAsString());
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return "meta:" + Base64.getEncoder().encodeToString(digest);
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private void loadState() {
        if (Files.notExists(statePath)) return;
        try (var reader = Files.newBufferedReader(statePath)) {
            Type type = new TypeToken<Map<String, Observed>>() {}.getType();
            Map<String, Observed> loaded = gson.fromJson(reader, type);
            for (var entry : loaded.entrySet()) {
                Observed old = entry.getValue();
                UUID.fromString(old.uid());
                if (old.count() <= 0 || old.owner() == null || old.playerUuid() == null || old.itemId() == null || old.fingerprint() == null
                        || !entry.getKey().matches("paper:player:" + old.playerUuid()
                        + ":(inventory:([0-9]|[12][0-9]|3[0-5])|ender:([0-9]|1[0-9]|2[0-6]))")) {
                    throw new IllegalStateException("Invalid observation " + entry.getKey());
                }
            }
            loaded.forEach(this::put);
            Path generation = statePath.resolveSibling(statePath.getFileName() + ".generation");
            if (!Files.exists(generation) || !Files.readString(generation).equals(ledger.generation())) {
                stateDirty = true;
                System.err.println("[AdminTools] Unpaired checkpoints, reconciling observed slots against ledger");
            }
        } catch (Exception exception) {
            throw AuditFiles.invalid(statePath, exception);
        }
    }

    private void saveState() {
        try {
            AuditFiles.save(statePath, Map.copyOf(previous));
            Files.writeString(statePath.resolveSibling(statePath.getFileName() + ".generation"), ledger.generation());
            stateDirty = false;
        } catch (Exception exception) {
            System.err.println("[AdminTools] Failed to save Paper item locations: " + exception.getMessage());
        }
    }

    private record RawStack(UUID playerUuid, String owner, String itemId, int count,
                            String fingerprint, ItemStack stack, Inventory inventory, int slot, boolean unchanged) {
        Observed observe(String uid) {
            return new Observed(uid, playerUuid, owner, itemId, count, fingerprint);
        }
    }

    private record Observed(String uid, UUID playerUuid, String owner, String itemId,
                            int count, String fingerprint) {}

    private record PendingAction(ItemAction action, String actor) {}
}
