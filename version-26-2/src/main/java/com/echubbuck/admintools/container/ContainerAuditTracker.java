package com.echubbuck.admintools.container;

import com.echubbuck.admintools.common.ItemAction;
import com.echubbuck.admintools.common.ItemLedger;
import com.echubbuck.admintools.common.ItemMovementEvent;
import com.echubbuck.admintools.identity.ItemIdentityManager;
import com.echubbuck.admintools.common.AuditFiles;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Tracks player-opened chest-like containers and writes one JSONL file per location. */
public class ContainerAuditTracker {
    private static final Path LOG_ROOT = Path.of("logs", "admintools", "containers");
    private static final int MAX_RECENT_EVENTS = 500;

    private final ItemIdentityManager identityManager;
    private final ItemLedger ledger;
    /** One shared session per physical container, even when several players have it open. */
    private final Map<String, Session> sessions = new HashMap<>();
    private final Map<UUID, Map<String, Integer>> movements = new HashMap<>();
    private final Deque<ContainerAuditEvent> recentEvents = new ArrayDeque<>();
    private boolean enabled = true;

    public ContainerAuditTracker(ItemIdentityManager identityManager) {
        this.identityManager = identityManager;
        this.ledger = identityManager.ledger();
    }

    public void setEnabled(boolean enabled) {
        if (this.enabled && !enabled) close();
        this.enabled = enabled;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public synchronized boolean hasActiveSession(UUID playerUuid) {
        if (!enabled) return false;
        for (Session session : sessions.values()) {
            if (session.activePlayers().contains(playerUuid)) return true;
        }
        return false;
    }

    public synchronized void sampleOpen() {
        for (Session session : sessions.values()) sample(session);
    }

    public synchronized int residual(UUID player, String uid, int delta) {
        int observed = movements.getOrDefault(player, Map.of()).getOrDefault(uid, 0);
        if (Integer.signum(observed) != -Integer.signum(delta)) return delta;
        return Integer.signum(delta) * Math.max(0, Math.abs(delta) - Math.abs(observed));
    }

    public synchronized void endTick() { movements.clear(); }

    public ContainerKey keyFor(BlockEntity blockEntity) {
        if (!enabled || !(blockEntity instanceof Container)) return null;
        return ContainerKey.from(blockEntity);
    }

    public synchronized void onOpen(ServerPlayer player, BlockEntity blockEntity) {
        if (!enabled || !(blockEntity instanceof Container container)) return;
        ContainerKey key = keyFor(blockEntity);
        if (key == null) return;

        Session existing = sessions.get(key.id());
        if (existing != null) {
            existing.players().putIfAbsent(player.getUUID(), player.getScoreboardName());
            existing.activePlayers().add(player.getUUID());
            return;
        }
        Map<UUID, String> players = new LinkedHashMap<>();
        players.put(player.getUUID(), player.getScoreboardName());
        java.util.Set<UUID> activePlayers = new java.util.HashSet<>();
        activePlayers.add(player.getUUID());
        Container resolved = resolveContainer(blockEntity);
        var baseline = snapshot(resolved, key);
        sessions.put(key.id(), new Session(
                key,
                resolved,
                players,
                activePlayers,
                baseline, new HashMap<>(baseline),
                System.currentTimeMillis()));
    }

    public synchronized void onClose(ServerPlayer player, BlockEntity blockEntity) {
        if (!enabled || !(blockEntity instanceof Container)) return;
        ContainerKey key = keyFor(blockEntity);
        if (key == null) return;
        Session session = sessions.get(key.id());
        if (session == null) return;
        if (!session.activePlayers().contains(player.getUUID())) return;
        sample(session);
        session.activePlayers().remove(player.getUUID());
        if (session.activePlayers().isEmpty()) finish(key.id());
    }

    /** Flushes sessions when a player disconnects so their last changes are not lost. */
    public synchronized void forgetPlayer(UUID playerUuid) {
        Iterator<Map.Entry<String, Session>> it = sessions.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, Session> entry = it.next();
            Session session = entry.getValue();
            session.activePlayers().remove(playerUuid);
            if (session.activePlayers().isEmpty()) {
                it.remove();
                finish(session);
            }
        }
    }

    /** Flushes all open sessions before the ledger/log writers are closed. */
    public synchronized void close() {
        List<Session> open = new ArrayList<>(sessions.values());
        sessions.clear();
        for (Session session : open) finish(session);
    }

    public List<ContainerAuditEvent> recentFor(ContainerKey key, int limit) {
        if (limit <= 0) return List.of();
        return readRecentEvents(key, limit);
    }

    public synchronized List<ContainerAuditEvent> recentEvents() {
        return new ArrayList<>(recentEvents);
    }

    private void finish(String key) {
        Session session = sessions.remove(key);
        if (session != null) finish(session);
    }

    private static Map<String, Integer> totals(Map<String, StackSnapshot> stacks) {
        Map<String, Integer> result = new LinkedHashMap<>();
        stacks.values().forEach(stack -> result.merge(stack.itemId(), stack.count(), Integer::sum));
        return result;
    }

    // Compare consecutive observations for item history, but retain the opening
    // material totals separately for the shared-session summary.
    private void sample(Session session) {
        var current = snapshot(session.container(), session.containerKey());
        var previous = session.last();
        var uids = new java.util.HashSet<>(previous.keySet());
        uids.addAll(current.keySet());
        var deltas = new HashMap<String, Integer>();
        for (String uid : uids) {
            int before = previous.containsKey(uid) ? previous.get(uid).count() : 0;
            int after = current.containsKey(uid) ? current.get(uid).count() : 0;
            if (before != after) deltas.put(uid, after - before);
        }
        // A child created inside this inventory accounts for a corresponding parent loss.
        for (String uid : deltas.keySet()) {
            var entry = ledger.entry(uid);
            if (deltas.get(uid) <= 0 || previous.containsKey(uid) || entry == null
                    || !"SPLIT".equals(entry.creationSource) || entry.parents.isEmpty()) continue;
            String parent = entry.parents.getFirst();
            int internal = Math.min(deltas.get(uid), -deltas.getOrDefault(parent, 0));
            if (internal > 0) {
                deltas.merge(parent, internal, Integer::sum);
                deltas.merge(uid, -internal, Integer::sum);
            }
        }
        String viewers = playerNames(session);
        String location = session.containerKey().location();
        for (var change : deltas.entrySet()) {
            int delta = change.getValue();
            if (delta == 0) continue;
            String uid = change.getKey();
            boolean incoming = delta > 0;
            var stack = (incoming ? current : previous).get(uid);
            for (UUID player : session.activePlayers()) {
                movements.computeIfAbsent(player, ignored -> new HashMap<>()).merge(uid, delta, Integer::sum);
            }
            ledger.recordEvent(ItemMovementEvent.of(uid,
                    incoming ? ItemAction.CONTAINER_DEPOSIT : ItemAction.CONTAINER_WITHDRAWAL,
                    stack.itemId(), Math.abs(delta), viewers, incoming ? viewers : location,
                    incoming ? location : viewers, location));
            // Never write a viewer list or the remaining chest quantity as the receiver.
            var entry = ledger.entry(uid);
            if (!incoming && !current.containsKey(uid) && entry != null && location.equals(entry.currentLocation))
                ledger.setOwnerLocation(uid, "unknown", "unknown");
        }
        previous.clear();
        previous.putAll(current);
    }

    private void finish(Session session) {
        sample(session);
        var net = totals(session.last());
        totals(session.baseline()).forEach((item, count) -> net.merge(item, -count, Integer::sum));
        Map<String, Integer> added = new LinkedHashMap<>();
        Map<String, Integer> removed = new LinkedHashMap<>();
        net.forEach((item, delta) -> {
            if (delta > 0) added.put(item, delta);
            if (delta < 0) removed.put(item, -delta);
        });

        ContainerAuditEvent event = new ContainerAuditEvent(
                session.openedAt(),
                System.currentTimeMillis(),
                playerNames(session),
                playerUuids(session),
                session.containerKey().dimension(),
                session.containerKey().type(),
                session.containerKey().x(),
                session.containerKey().y(),
                session.containerKey().z(),
                added,
                removed);
        synchronized (recentEvents) {
            recentEvents.addLast(event);
            while (recentEvents.size() > MAX_RECENT_EVENTS) recentEvents.removeFirst();
        }
        append(event);
    }

    private Map<String, StackSnapshot> snapshot(Container container, ContainerKey key) {
        Map<String, StackSnapshot> out = new HashMap<>();
        for (int slot = 0; slot < container.getContainerSize(); slot++) {
            ItemStack stack = container.getItem(slot);
            if (stack == null || stack.isEmpty()) continue;
            UUID uid = identityManager.ensureIdentity(stack, "CONTAINER_OBSERVE", null, null);
            String uidString = uid.toString();
            String itemId = identityManager.itemId(stack);
            StackSnapshot previous = out.get(uidString);
            int total = (previous == null ? 0 : previous.count()) + stack.getCount();
            out.put(uidString, new StackSnapshot(itemId, total));
            ledger.setOwnerLocation(uidString, "container", key.location());
            ledger.updateCount(uidString, total);
        }
        return out;
    }

    private Container resolveContainer(BlockEntity blockEntity) {
        if (blockEntity instanceof ChestBlockEntity
                && blockEntity.getLevel() != null
                && blockEntity.getBlockState().getBlock() instanceof ChestBlock chestBlock) {
            Container combined = ChestBlock.getContainer(chestBlock, blockEntity.getBlockState(),
                    blockEntity.getLevel(), blockEntity.getBlockPos(), true);
            if (combined != null) return combined;
        }
        return (Container) blockEntity;
    }

    private void append(ContainerAuditEvent event) {
        Path path = logPath(event.key());
        try {
            AuditFiles.append(path, event);
        } catch (IOException e) {
            System.err.println("[AdminTools] Container audit write failed: " + e.getMessage());
        }
    }

    private List<ContainerAuditEvent> readRecentEvents(ContainerKey key, int limit) {
        return AuditFiles.recent(logPath(key), ContainerAuditEvent.class, limit);
    }

    private Path logPath(ContainerKey key) {
        return LOG_ROOT.resolve(safe(key.dimension()))
                .resolve(safe(key.type()) + "_" + key.x() + "_" + key.y() + "_" + key.z() + ".jsonl");
    }

    private static String safe(String value) {
        return value.replaceAll("[^a-zA-Z0-9._-]", "_");
    }

    private record StackSnapshot(String itemId, int count) {}

    private record Session(
            ContainerKey containerKey,
            Container container,
            Map<UUID, String> players,
            java.util.Set<UUID> activePlayers,
            Map<String, StackSnapshot> baseline, Map<String, StackSnapshot> last,
            long openedAt) {

    }

    private static String playerNames(Session session) {
        if (session.players().isEmpty()) return "disconnected";
        if (session.players().size() == 1) return session.players().values().iterator().next();
        return "multiple:" + String.join(",", session.players().values());
    }

    private static String playerUuids(Session session) {
        return session.players().keySet().stream().map(UUID::toString)
                .collect(java.util.stream.Collectors.joining(","));
    }
}
