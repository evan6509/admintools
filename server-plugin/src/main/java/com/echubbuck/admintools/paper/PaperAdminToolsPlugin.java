package com.echubbuck.admintools.paper;

import com.echubbuck.admintools.common.ActionLogger;
import com.echubbuck.admintools.common.ConfigManager;
import com.echubbuck.admintools.common.ItemLedger;
import com.echubbuck.admintools.common.ItemLedgerEntry;
import com.google.gson.Gson;
import com.google.gson.JsonParser;
import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.java.JavaPlugin;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

public final class PaperAdminToolsPlugin extends JavaPlugin {
    private static final Path CONFIG = Path.of("config", "admintools");
    private Platform platform;
    private volatile ConfigManager configManager;
    private PaperPermissionManager permissionManager;
    private ActionLogger actionLogger;
    private ItemLedger itemLedger;
    private InventoryViewer inventoryViewer;
    private PaperItemTracker itemTracker;
    private PaperContainerAuditor containerAuditor;
    private PaperAuditCommands auditCommands;

    @Override
    public void onEnable() {
        platform = Platform.detect(this);
        configManager = settings(CONFIG.resolve("config.json"));
        permissionManager = new PaperPermissionManager(CONFIG.resolve("permissions.json"));
        actionLogger = new ActionLogger() {
            @Override public synchronized void log(String admin, String action, String target, String result) {
                super.log(admin, action, target, result);
            }
        };
        // The shared ledger recovers from invalid input with an empty map.
        // Refuse startup instead of overwriting an unreadable existing snapshot.
        validateLedger(CONFIG.resolve("item_ledger.json"));
        itemLedger = new ItemLedger();
        inventoryViewer = new InventoryViewer(this);
        itemTracker = new PaperItemTracker(itemLedger);
        containerAuditor = new PaperContainerAuditor(this);
        auditCommands = new PaperAuditCommands(this);
        applyConfiguration();

        getServer().getPluginManager().registerEvents(inventoryViewer, this);
        getServer().getPluginManager().registerEvents(containerAuditor, this);
        getServer().getPluginManager().registerEvents(itemTracker, this);
        platform.start(itemTracker);
        AdminCommandRouter router = new AdminCommandRouter(this);
        for (String name : List.of("admintools", "invsee", "endersee", "adminaccess",
                "itemtrace", "adminitem", "containertrace")) {
            PluginCommand command = getCommand(name);
            if (command == null) throw new IllegalStateException("Missing command declaration: " + name);
            command.setExecutor(router);
            command.setTabCompleter(router);
        }
        getLogger().info("AdminTools enabled with " + platform.getClass().getSimpleName());
    }

    @Override
    public void onDisable() {
        if (platform != null) platform.close();
        if (inventoryViewer != null) inventoryViewer.close();
        if (containerAuditor != null) containerAuditor.close();
        if (itemTracker != null) itemTracker.close();
        if (itemLedger != null) itemLedger.close();
    }

    static void validateLedger(Path path) {
        if (!Files.exists(path)) return;
        try {
            var gson = new Gson();
            for (var entry : JsonParser.parseString(Files.readString(path)).getAsJsonObject().entrySet()) {
                var item = gson.fromJson(entry.getValue(), ItemLedgerEntry.class);
                if (!entry.getKey().equals(item.uid) || !item.uidUUID().toString().equals(item.uid) || item.itemId == null) {
                    throw new IllegalArgumentException("Invalid ledger identity");
                }
            }
        } catch (Exception invalid) {
            throw new IllegalStateException("Cannot load " + path, invalid);
        }
    }

    static ConfigManager settings(Path path) {
        try {
            ConfigManager settings = new ConfigManager(path);
            var json = JsonParser.parseString(Files.readString(path)).getAsJsonObject();
            for (String key : List.of("enable_inventory_viewer", "enable_ender_chest_viewer",
                    "log_actions_to_file", "invsee_edit_mode", "detect_creative_duplicates", "enable_container_audit")) {
                if (json.has(key) && !json.getAsJsonPrimitive(key).isBoolean()) throw new IllegalArgumentException(key);
            }
            if (json.has("ledger_max_entries")) {
                var limit = json.getAsJsonPrimitive("ledger_max_entries");
                if (!limit.isNumber() || limit.getAsBigDecimal().intValueExact() < 1) {
                    throw new IllegalArgumentException("ledger_max_entries");
                }
            }
            return settings;
        } catch (Exception invalid) {
            throw new IllegalStateException("Cannot load " + path + ": " + invalid.getMessage(), invalid);
        }
    }

    synchronized boolean reloadSettings() {
        try {
            ConfigManager next = settings(CONFIG.resolve("config.json"));
            if (!permissionManager.load()) return false;
            configManager = next;
            applyConfiguration();
            return true;
        } catch (IllegalStateException failure) {
            getLogger().warning(failure.getMessage());
            return false;
        }
    }

    Platform platform() { return platform; }

    private void applyConfiguration() {
        actionLogger.setWriteToFile(configManager.getBoolean("log_actions_to_file", true));
        itemLedger.setMaxEntries(configManager.getInt("ledger_max_entries", 5000));
        if (itemTracker != null) {
            itemTracker.setDetectCreative(configManager.getBoolean("detect_creative_duplicates", false));
        }
        if (containerAuditor != null) {
            containerAuditor.setEnabled(configManager.getBoolean("enable_container_audit", true));
        }
    }

    public ConfigManager config() { return configManager; }
    public PaperPermissionManager permissions() { return permissionManager; }
    public ActionLogger actionLogger() { return actionLogger; }
    public ItemLedger ledger() { return itemLedger; }
    public InventoryViewer inventoryViewer() { return inventoryViewer; }
    public PaperItemTracker itemTracker() { return itemTracker; }
    public PaperContainerAuditor containerAuditor() { return containerAuditor; }
    public PaperAuditCommands auditCommands() { return auditCommands; }
}
