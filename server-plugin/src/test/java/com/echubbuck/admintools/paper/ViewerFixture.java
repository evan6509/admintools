package com.echubbuck.admintools.paper;

import com.echubbuck.admintools.common.ActionLogger;
import com.echubbuck.admintools.common.ConfigManager;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.InventoryView;

import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;
import org.mockito.MockedStatic;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

final class ViewerFixture implements AutoCloseable {
    final MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class);
    final PaperAdminToolsPlugin plugin = mock(PaperAdminToolsPlugin.class);
    final PaperPermissionManager permissions = mock(PaperPermissionManager.class);
    final BukkitScheduler scheduler = mock(BukkitScheduler.class);
    final BukkitTask task = mock(BukkitTask.class);
    final List<Runnable> queued = new ArrayList<>();
    final List<Runnable> timers = new ArrayList<>();
    final Map<UUID, Player> players = new HashMap<>();
    final Map<Player, AtomicReference<InventoryView>> views = new HashMap<>();
    final InventoryViewer viewer;
    boolean cancelOpen;

    ViewerFixture() { this(false); }

    ViewerFixture(boolean regionized) {
        var platform = new Platform(plugin) {
            @Override boolean regionized() { return regionized; }
        };
        when(plugin.platform()).thenReturn(platform);
        var server = mock(org.bukkit.Server.class);
        when(plugin.getServer()).thenReturn(server);
        when(server.getPlayer(any(UUID.class))).thenAnswer(call -> players.get(call.getArgument(0)));
        when(plugin.permissions()).thenReturn(permissions);
        when(permissions.canUse(any(), anyString())).thenReturn(true);
        var config = mock(ConfigManager.class);
        when(config.getBoolean(anyString(), anyBoolean())).thenReturn(true);
        when(plugin.config()).thenReturn(config);
        when(plugin.actionLogger()).thenReturn(mock(ActionLogger.class));
        when(plugin.itemTracker()).thenReturn(mock(PaperItemTracker.class));
        when(plugin.getLogger()).thenReturn(java.util.logging.Logger.getAnonymousLogger());
        bukkit.when(Bukkit::getScheduler).thenReturn(scheduler);
        bukkit.when(Bukkit::getOnlinePlayers).thenAnswer(call -> players.values());
        bukkit.when(() -> Bukkit.getPlayer(any(UUID.class))).thenAnswer(call -> players.get(call.getArgument(0)));
        bukkit.when(() -> Bukkit.createInventory(nullable(InventoryHolder.class), anyInt(), anyString()))
                .thenAnswer(call -> {
                    var inventory = PaperTestSupport.inventory(Inventory.class, call.getArgument(1));
                    InventoryHolder holder = call.getArgument(0);
                    when(inventory.getHolder()).thenReturn(holder);
                    return inventory;
                });
        when(scheduler.runTask(eq(plugin), any(Runnable.class))).thenAnswer(call -> {
            queued.add(call.getArgument(1)); return task;
        });
        when(scheduler.runTaskTimer(eq(plugin), any(Runnable.class), anyLong(), anyLong())).thenAnswer(call -> {
            timers.add(call.getArgument(1)); return task;
        });
        viewer = new InventoryViewer(plugin);
    }

    Player player(String name) {
        Player player = PaperTestSupport.player(name);
        players.put(player.getUniqueId(), player);
        AtomicReference<InventoryView> current = new AtomicReference<>(view(player,
                PaperTestSupport.inventory(Inventory.class, 27)));
        views.put(player, current);
        when(player.getOpenInventory()).thenAnswer(call -> current.get());
        when(player.openInventory(any(Inventory.class))).thenAnswer(call -> {
            viewer.onClose(new InventoryCloseEvent(current.get()));
            if (cancelOpen) return null;
            InventoryView next = view(player, call.getArgument(0));
            current.set(next);
            return next;
        });
        doAnswer(call -> {
            viewer.onClose(new InventoryCloseEvent(current.get()));
            current.set(view(player, PaperTestSupport.inventory(Inventory.class, 27)));
            return null;
        }).when(player).closeInventory();
        return player;
    }

    InventoryView view(Player player, Inventory top) {
        InventoryView view = mock(InventoryView.class);
        when(view.getPlayer()).thenReturn(player);
        when(view.getTopInventory()).thenReturn(top);
        Inventory bottom = player.getInventory();
        when(view.getBottomInventory()).thenReturn(bottom);
        return view;
    }

    void tick() { List.copyOf(timers).forEach(Runnable::run); }
    @Override public void close() { bukkit.close(); }
}
