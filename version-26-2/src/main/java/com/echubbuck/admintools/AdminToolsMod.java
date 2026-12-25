package com.echubbuck.admintools;

import com.echubbuck.admintools.common.*;
import com.echubbuck.admintools.antixray.AdminToolsAntiXray;
import com.echubbuck.admintools.antixray.AntiXrayCompatibility;
import com.echubbuck.admintools.container.ContainerAuditTracker;
import com.echubbuck.admintools.commands.*;
import com.echubbuck.admintools.gui.*;
import com.echubbuck.admintools.identity.*;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;

public class AdminToolsMod implements ModInitializer {
    public static final String MOD_ID = "admintools";

    private static PermissionManager permissionManager;
    private static ActionLogger actionLogger;
    private static ConfigManager configManager;
    /** Null when another installed mod replaces the integrated engine. */
    private static AdminToolsAntiXray antiXray;

    private static ItemLedger itemLedger;
    private static ItemIdentityManager itemIdentityManager;
    private static ItemEventSink itemEventSink;
    private static ItemDuplicateDetector itemDuplicateDetector;
    private static ContainerAuditTracker containerAuditTracker;
    private static ItemMovementTracker itemMovementTracker;

    @Override
    public void onInitialize() {
        permissionManager = new PermissionManager();
        actionLogger = new ActionLogger();
        configManager = new ConfigManager();
        AntiXrayCompatibility.conflict().ifPresentOrElse(
                mod -> System.out.println("[AdminTools] Detected mod '" + mod
                        + "'; the integrated anti-xray is disabled"),
                () -> antiXray = new AdminToolsAntiXray());

        itemLedger = new ItemLedger();
        itemIdentityManager = new ItemIdentityManager(itemLedger);
        itemDuplicateDetector = new ItemDuplicateDetector(itemIdentityManager);
        containerAuditTracker = new ContainerAuditTracker(itemIdentityManager);
        itemMovementTracker = new ItemMovementTracker(itemIdentityManager, itemDuplicateDetector, containerAuditTracker);
        itemEventSink = new ItemEventSink(itemIdentityManager, itemMovementTracker);
        applyConfiguration();

        registerCommands();
        registerEvents();
    }

    private void registerCommands() {
        CommandRegistrationCallback.EVENT.register((dispatcher, context, environment) -> {
            InvSeeCommand.register(dispatcher);
            EnderSeeCommand.register(dispatcher);
            AdminAccessCommand.register(dispatcher);
            ItemTraceCommand.register(dispatcher);
            ContainerTraceCommand.register(dispatcher);
            AdminItemCommand.register(dispatcher, context);
            AdminToolsCommand.register(dispatcher);
        });
    }

    private void registerEvents() {
        ServerTickEvents.START_SERVER_TICK.register(itemMovementTracker::onServerTick);

        PlayerBlockBreakEvents.BEFORE.register((world, player, pos, state, blockEntity) -> {
            if (player != null) {
                // Mark before drops are spawned; AFTER is too late for some blocks.
                itemEventSink.onBreak(player);
            }
            return true;
        });

        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            var player = handler.getPlayer();
            if (player != null) {
                itemMovementTracker.baselinePlayer(player);
            }
        });

        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            var player = handler.getPlayer();
            if (player != null) {
                containerAuditTracker.forgetPlayer(player.getUUID());
                itemMovementTracker.forgetPlayer(player.getUUID());
                itemEventSink.forgetPlayer(player.getUUID());
            }
        });

        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            containerAuditTracker.close();
            itemLedger.save();
            itemLedger.close();
        });

        PlayerBlockBreakEvents.CANCELED.register((world, player, pos, state, blockEntity) -> {
            if (player != null) {
                itemEventSink.forgetPlayer(player.getUUID());
            }
        });
    }

    public static PermissionManager getPermissionManager() { return permissionManager; }
    public static boolean hasAccess(net.minecraft.commands.CommandSourceStack source, String permission) {
        return permissionManager.canUse(source, permission);
    }
    public static ActionLogger getActionLogger() { return actionLogger; }
    public static ConfigManager getConfigManager() { return configManager; }

    public static boolean reloadConfiguration(net.minecraft.server.MinecraftServer server) {
        boolean configLoaded = configManager.load();
        boolean permissionsLoaded = permissionManager.load();
        boolean antiXrayLoaded = antiXray == null || antiXray.reload(server);
        if (configLoaded) applyConfiguration();
        return configLoaded && permissionsLoaded && antiXrayLoaded;
    }

    private static void applyConfiguration() {
        actionLogger.setWriteToFile(configManager.getBoolean("log_actions_to_file", true));
        itemLedger.setMaxEntries(configManager.getInt("ledger_max_entries", 5000));
        itemDuplicateDetector.setDetectCreative(
                configManager.getBoolean("detect_creative_duplicates", false));
        containerAuditTracker.setEnabled(configManager.getBoolean("enable_container_audit", true));
    }

    public static ItemLedger getItemLedger() { return itemLedger; }
    public static ItemIdentityManager getItemIdentityManager() { return itemIdentityManager; }
    public static ItemEventSink getItemEventSink() { return itemEventSink; }
    public static ItemDuplicateDetector getItemDuplicateDetector() { return itemDuplicateDetector; }
    public static ContainerAuditTracker getContainerAuditTracker() { return containerAuditTracker; }
    public static ItemMovementTracker getItemMovementTracker() { return itemMovementTracker; }
}
