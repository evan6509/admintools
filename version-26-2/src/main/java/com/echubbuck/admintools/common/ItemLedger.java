package com.echubbuck.admintools.common;

import com.google.gson.reflect.TypeToken;

import java.io.IOException;
import java.lang.reflect.Type;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class ItemLedger {
    private static final Path CONFIG_PATH = Path.of("config", "admintools", "item_ledger.json");
    private static final Path EVENT_LOG = Path.of("logs", "admintools", "item_ledger.jsonl");
    private static final Path DUPLICATE_LOG = Path.of("logs", "admintools", "item_duplicates.jsonl");

    private static final int MAX_EVENTS = 2000;
    private static final int DEFAULT_MAX_ENTRIES = 5000;
    /** Statuses of entries that are safe to evict first when over the cap. */
    private static final Set<String> TERMINAL_STATUSES = Set.of(
            "REMOVED", "MERGED", "DESTROYED", "CONSUMED", "UNDELIVERED");

    private final Path configPath;
    private final Path eventLog;
    private final Path duplicateLog;
    private final Map<String, ItemLedgerEntry> entries = new java.util.LinkedHashMap<>(128, .75f, true);
    private final Map<String, String> locations = new java.util.HashMap<>();
    private final Path cold;
    private final AuditFiles.History history;
    private final AuditFiles.History duplicates;
    private final Set<String> promoted = new java.util.HashSet<>();
    private final Deque<ItemMovementEvent> recentEvents = new ArrayDeque<>();
    private final List<ItemMovementEvent> duplicateAlerts = new ArrayList<>();
    private volatile boolean dirty = false;
    private volatile int maxEntries = DEFAULT_MAX_ENTRIES;

    public ItemLedger() {
        this(CONFIG_PATH, EVENT_LOG, DUPLICATE_LOG);
    }

    /** Test hook: redirect persistence to custom paths. */
    public ItemLedger(Path configPath, Path eventLog, Path duplicateLog) {
        this.configPath = configPath;
        cold = configPath.resolveSibling(configPath.getFileName() + ".cold");
        history = new AuditFiles.History(eventLog);
        duplicates = new AuditFiles.History(duplicateLog);
        this.eventLog = eventLog;
        this.duplicateLog = duplicateLog;
        try {
            Files.createDirectories(this.eventLog.getParent());
            Files.createDirectories(this.duplicateLog.getParent());
        } catch (IOException e) {
            System.err.println("[AdminTools] Failed to create ledger dirs: " + e.getMessage());
        }
        load();
    }

    // --- Identity registration ---

    public synchronized void registerIdentity(ItemIdentity identity, String itemId, int count, String owner, String location) {
        var value = new ItemLedgerEntry(identity, itemId, count, owner, location);
        entries.put(identity.uidString(), value);
        index(value);
        dirty = true;
    }

    private void index(ItemLedgerEntry entry) {
        if (entry.currentLocation != null && entry.currentLocation.startsWith("paper:player:"))
            locations.put(entry.currentLocation, entry.uid);
    }

    public synchronized String recoverAtLocation(String location, String item) {
        String uid = locations.get(location);
        if (uid == null) return null;
        var value = entry(uid);
        return value != null && location.equals(value.currentLocation) && item.equals(value.itemId)
                && "ACTIVE".equals(value.status) ? uid : null;
    }

    private Path coldPath(String uid) {
        String key = java.util.UUID.fromString(uid).toString();
        return cold.resolve(key.substring(0, 2)).resolve(key + ".json");
    }

    public synchronized ItemLedgerEntry entry(String uid) {
        ItemLedgerEntry value = entries.get(uid);
        if (value != null || !Files.exists(cold)) return value;
        Path path = coldPath(uid);
        if (Files.notExists(path)) return null;
        value = readCold(path);
        entries.put(uid, value);
        promoted.add(uid);
        return value;
    }

    public synchronized ItemLedgerEntry metadata(String uid) {
        var value = entries.get(uid);
        if (value != null) return new ItemLedgerEntry(value);
        Path path = coldPath(uid);
        return Files.exists(path) ? readCold(path) : null;
    }

    public synchronized boolean has(String uid) {
        return entries.containsKey(uid) || Files.exists(cold) && Files.exists(coldPath(uid));
    }

    public synchronized void updateCount(String uid, int count) {
        ItemLedgerEntry e = entry(uid);
        if (e != null && e.count != count) {
            e.count = count;
            e.lastSeen = System.currentTimeMillis();
            dirty = true;
        }
    }

    public synchronized void setOwnerLocation(String uid, String owner, String location) {
        ItemLedgerEntry e = entry(uid);
        if (e != null && (!java.util.Objects.equals(owner, e.currentOwner)
                || !java.util.Objects.equals(location, e.currentLocation))) {
            locations.remove(e.currentLocation, uid);
            e.currentOwner = owner;
            e.currentLocation = location;
            index(e);
            e.lastSeen = System.currentTimeMillis();
            dirty = true;
        }
    }

    public synchronized void setStatus(String uid, String status) {
        ItemLedgerEntry e = entry(uid);
        if (e != null) {
            e.status = status;
            e.lastSeen = System.currentTimeMillis();
            dirty = true;
        }
    }

    public synchronized void addParent(String uid, String parentUid) {
        ItemLedgerEntry e = entry(uid);
        if (e != null && !e.parents.contains(parentUid)) {
            e.parents.add(parentUid);
            dirty = true;
        }
    }

    public synchronized void setCreatorName(String uid, String creatorName) {
        ItemLedgerEntry e = entry(uid);
        if (e != null) {
            e.creatorName = creatorName;
            dirty = true;
        }
    }

    public synchronized void setMaxEntries(int maxEntries) {
        this.maxEntries = Math.max(100, maxEntries);
    }

    // --- Events ---

    public void recordEvent(ItemMovementEvent evt) {
        synchronized (recentEvents) {
            recentEvents.addLast(evt);
            if (recentEvents.size() > MAX_EVENTS) recentEvents.removeFirst();
        }
        appendJsonLine(eventLog, evt);
    }

    public void recordDuplicate(ItemMovementEvent evt) {
        synchronized (duplicateAlerts) {
            duplicateAlerts.add(evt);
            if (duplicateAlerts.size() > 500) duplicateAlerts.remove(0);
        }
        appendJsonLine(duplicateLog, evt);
    }

    // --- Queries ---

    public synchronized List<ItemLedgerEntry> allEntries() {
        var all = new java.util.HashMap<>(entries);
        forEachCold(e -> all.putIfAbsent(e.uid, e));
        return new ArrayList<>(all.values());
    }

    public List<ItemMovementEvent> recent(int n) {
        synchronized (recentEvents) {
            int size = recentEvents.size();
            List<ItemMovementEvent> out = new ArrayList<>(Math.min(n, size));
            var it = recentEvents.descendingIterator();
            for (int i = 0; i < n && it.hasNext(); i++) out.add(it.next());
            return out;
        }
    }

    public List<ItemMovementEvent> eventsByOwner(String owner) {
        return filterEvents(e -> (e.to() != null && e.to().equals(owner)) || owner.equals(e.from()));
    }

    public List<ItemMovementEvent> eventsByItem(String itemId) {
        return filterEvents(e -> itemId.equals(e.itemId()));
    }

    public List<ItemMovementEvent> eventsByUid(String uid) {
        return filterEvents(e -> uid.equals(e.uid()));
    }

    /** Reads one newest-first page from the durable JSONL event history. */
    public EventPage eventPageByUid(String uid, int page, int pageSize) {
        return history.page(uid, Math.max(1, page), Math.clamp(pageSize, 1, 1000));
    }

    public int duplicateAlertCount(String uid) {
        return duplicates.page(uid, 1, 0).total();
    }

    public record EventPage(List<ItemMovementEvent> events, int total) {}

    public List<ItemMovementEvent> duplicateAlerts() {
        synchronized (duplicateAlerts) {
            return new ArrayList<>(duplicateAlerts);
        }
    }

    private List<ItemMovementEvent> filterEvents(java.util.function.Predicate<ItemMovementEvent> pred) {
        synchronized (recentEvents) {
            List<ItemMovementEvent> out = new ArrayList<>();
            for (ItemMovementEvent e : recentEvents) {
                if (pred.test(e)) out.add(e);
            }
            return out;
        }
    }

    // --- Persistence ---

    public synchronized boolean saveIfDirty() {
        return !dirty && entries.size() <= maxEntries || save();
    }

    public synchronized boolean save() {
        try {
            var snapshot = new java.util.LinkedHashMap<String, ItemLedgerEntry>();
            entries.forEach((key, value) -> snapshot.put(key, new ItemLedgerEntry(value)));
            // Evict terminal entries first. Persist live overflow by canonical UID before
            // replacing the checkpoint, so a failed spill cannot lose a live identity.
            var candidates = new ArrayList<>(snapshot.values());
            candidates.sort(Comparator.comparing(e -> !TERMINAL_STATUSES.contains(e.status)));
            for (var entry : candidates) {
                if (snapshot.size() <= maxEntries) break;
                if (!TERMINAL_STATUSES.contains(entry.status)) {
                    AuditFiles.save(coldPath(entry.uid), entry);
                    promoted.remove(entry.uid);
                }
                snapshot.remove(entry.uid);
            }
            AuditFiles.save(configPath, snapshot);
            for (String uid : promoted) Files.deleteIfExists(coldPath(uid));
            promoted.clear();
            entries.keySet().retainAll(snapshot.keySet());
            for (var entry : candidates) {
                if (!snapshot.containsKey(entry.uid) && TERMINAL_STATUSES.contains(entry.status))
                    locations.remove(entry.currentLocation, entry.uid);
            }
            dirty = false;
            return true;
        } catch (IOException | com.google.gson.JsonIOException failure) {
            System.err.println("[AdminTools] Failed to save ledger: " + failure);
            dirty = true;
            return false;
        }
    }

    public String generation() {
        try {
            return Files.notExists(configPath) ? "none" :
                    Files.getLastModifiedTime(configPath) + "-" + Files.size(configPath);
        } catch (IOException failure) { throw new java.io.UncheckedIOException(failure); }
    }

    private final java.util.concurrent.ThreadPoolExecutor readers = new java.util.concurrent.ThreadPoolExecutor(
            1, 1, 30, java.util.concurrent.TimeUnit.SECONDS, new java.util.concurrent.ArrayBlockingQueue<>(64),
            Thread.ofPlatform().daemon().name("AdminTools-history").factory());

    public <T> void query(java.util.function.Supplier<T> read, java.util.function.Consumer<T> deliver) {
        try {
            readers.execute(() -> {
                T value = null;
                try { value = read.get(); }
                catch (RuntimeException failure) { System.err.println("[AdminTools] History read failed: " + failure); }
                if (!readers.isShutdown()) deliver.accept(value);
            });
        } catch (java.util.concurrent.RejectedExecutionException busy) {
            deliver.accept(null);
        }
    }

    public record Trace(ItemLedgerEntry entry, EventPage history, int alerts) {}

    public Trace trace(String uid, int page, int pageSize) {
        return new Trace(metadata(uid), eventPageByUid(uid, page, pageSize), duplicateAlertCount(uid));
    }

    public void close() { readers.shutdownNow(); }

    private static void validate(String uid, ItemLedgerEntry value) {
        if (value == null || !uid.equals(value.uid) || !uid.equals(value.uidUUID().toString())
                || value.itemId == null || value.itemId.isBlank() || value.count < 0
                || value.creationTime <= 0 || value.creationSource == null || value.lastSeen <= 0
                || value.parents == null || value.parents.stream().anyMatch(java.util.Objects::isNull)
                || !("ACTIVE".equals(value.status) || TERMINAL_STATUSES.contains(value.status)))
            throw new IllegalArgumentException("Invalid identity " + uid);
    }

    private ItemLedgerEntry readCold(Path path) {
        try (var reader = Files.newBufferedReader(path)) {
            var entry = AuditFiles.JSON.fromJson(reader, ItemLedgerEntry.class);
            validate(entry.uid, entry);
            if (!coldPath(entry.uid).equals(path)) throw new IOException("Wrong cold identity");
            return entry;
        } catch (Exception failure) { throw AuditFiles.invalid(path, failure); }
    }

    private void forEachCold(java.util.function.Consumer<ItemLedgerEntry> action) {
        if (Files.notExists(cold)) return;
        try (var files = Files.walk(cold)) {
            files.filter(p -> p.toString().endsWith(".json")).forEach(p -> action.accept(readCold(p)));
        } catch (IOException failure) { throw AuditFiles.invalid(cold, failure); }
    }

    private void load() {
        forEachCold(this::index);
        if (Files.notExists(configPath)) {
            if (Files.exists(configPath.resolveSibling(configPath.getFileName() + ".bak")))
                throw new IllegalStateException("Ledger missing with prior generation present: " + configPath);
            return;
        }
        try (var reader = Files.newBufferedReader(configPath)) {
            Type type = new TypeToken<Map<String, ItemLedgerEntry>>() {}.getType();
            Map<String, ItemLedgerEntry> loaded = AuditFiles.JSON.fromJson(reader, type);
            loaded.forEach(ItemLedger::validate);
            entries.putAll(loaded);
            loaded.values().forEach(this::index);
            if (Files.exists(cold)) for (String uid : loaded.keySet()) {
                if (Files.exists(coldPath(uid))) promoted.add(uid);
            }
        } catch (Exception failure) { throw AuditFiles.invalid(configPath, failure); }
    }

    private void appendJsonLine(Path path, Object obj) {
        try { AuditFiles.append(path, obj); }
        catch (IOException failure) { System.err.println("[AdminTools] Ledger write failed: " + failure); }
    }
}
