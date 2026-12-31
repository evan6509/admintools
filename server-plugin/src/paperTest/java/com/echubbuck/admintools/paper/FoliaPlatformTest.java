package com.echubbuck.admintools.paper;

import com.echubbuck.admintools.common.ActionLogger;
import com.echubbuck.admintools.common.ConfigManager;
import io.papermc.paper.threadedregions.scheduler.EntityScheduler;
import io.papermc.paper.threadedregions.scheduler.RegionScheduler;
import org.bukkit.Material;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.mockito.Mockito.*;

class FoliaPlatformTest {
    final PaperAdminToolsPlugin plugin = mock(PaperAdminToolsPlugin.class);
    final Server server = mock(Server.class);
    final FoliaPlatform platform = new FoliaPlatform(plugin);
    final Player admin = PaperTestSupport.player("Admin");
    final Player target = PaperTestSupport.player("Target");
    final PaperPermissionManager permissions = mock(PaperPermissionManager.class);
    final ArgumentCaptor<Runnable> read = ArgumentCaptor.captor();
    final ArgumentCaptor<Runnable> reply = ArgumentCaptor.captor();
    InventoryViewer viewer;

    @BeforeEach void setup() {
        when(plugin.getServer()).thenReturn(server);
        when(plugin.platform()).thenReturn(platform);
        var config = mock(ConfigManager.class);
        when(config.getBoolean(anyString(), anyBoolean())).thenReturn(true);
        when(plugin.config()).thenReturn(config);
        when(plugin.permissions()).thenReturn(permissions);
        when(permissions.canUse(any(), anyString())).thenReturn(true);
        when(plugin.actionLogger()).thenReturn(mock(ActionLogger.class));
        for (var player : new Player[]{admin, target}) {
            var scheduler = mock(EntityScheduler.class);
            when(player.getScheduler()).thenReturn(scheduler);
            var id = player.getUniqueId();
            when(server.getPlayer(id)).thenReturn(player);
            var action = player == admin ? reply : read;
            when(scheduler.execute(eq(plugin), action.capture(), any(), eq(1L))).thenReturn(true);
        }
        when(server.isOwnedByCurrentRegion(admin)).thenReturn(true);
        viewer = new InventoryViewer(plugin);
    }

    @Test void readOnlySnapshotRequiresBothOwningCallbacksAndFreshPermission() {
        target.getInventory().setItem(1, PaperTestSupport.item(Material.DIAMOND, 3));
        clearInvocations(target);
        viewer.openInventory(admin, target, false);
        verify(target, never()).getInventory();
        when(server.isOwnedByCurrentRegion(admin)).thenReturn(false);
        when(server.isOwnedByCurrentRegion(target)).thenReturn(true);
        read.getValue().run();
        verify(target).getInventory();
        verify(admin, never()).sendMessage(anyString());
        when(server.isOwnedByCurrentRegion(admin)).thenReturn(true);
        when(permissions.canUse(any(), anyString())).thenReturn(false);
        reply.getValue().run();
        verify(admin, never()).sendMessage(anyString());
        verify(server, never()).getScheduler();
    }

    @Test void migrationAndReconnectPreventEditsAndStaleReads() {
        viewer.openInventory(admin, target, true);
        verify(target, never()).getInventory();
        when(server.isOwnedByCurrentRegion(target)).thenReturn(true);
        viewer.openInventory(admin, target, true);
        clearInvocations(target);
        when(server.isOwnedByCurrentRegion(target)).thenReturn(false);
        viewer.swap(admin, target, 0, 1);
        verify(target, never()).getInventory();
        viewer.openInventory(admin, target, false);
        when(server.isOwnedByCurrentRegion(target)).thenReturn(true);
        var id = target.getUniqueId();
        when(server.getPlayer(id)).thenReturn(mock(Player.class));
        read.getValue().run();
        verify(target, never()).getInventory();
    }

    @Test void lostOwnershipReleasesViewerWithoutReadingInventory() throws Exception {
        var world = mock(World.class);
        when(world.getName()).thenReturn("test");
        when(server.isOwnedByCurrentRegion(world, 0, 0, 1)).thenReturn(true);
        var auditor = new PaperContainerAuditor(plugin);
        var storage = PaperTestSupport.inventory(org.bukkit.inventory.Inventory.class, 27);
        when(storage.getHolder()).thenReturn(mock(org.bukkit.block.Barrel.class));
        when(storage.getLocation()).thenReturn(new org.bukkit.Location(world, 1, 2, 3));
        var view = mock(org.bukkit.inventory.InventoryView.class);
        when(view.getPlayer()).thenReturn(admin);
        when(view.getTopInventory()).thenReturn(storage);
        var sessions = PaperContainerAuditor.class.getDeclaredField("sessions");
        sessions.setAccessible(true);
        var active = (java.util.Map<?, ?>) sessions.get(auditor);
        auditor.onOpen(new org.bukkit.event.inventory.InventoryOpenEvent(view));
        org.junit.jupiter.api.Assertions.assertEquals(1, active.size());
        when(server.isOwnedByCurrentRegion(admin)).thenReturn(false);
        clearInvocations(storage);
        auditor.onClose(new org.bukkit.event.inventory.InventoryCloseEvent(view));
        verifyNoInteractions(storage);
        org.junit.jupiter.api.Assertions.assertTrue(active.isEmpty());
        when(server.isOwnedByCurrentRegion(admin)).thenReturn(true);
        auditor.onOpen(new org.bukkit.event.inventory.InventoryOpenEvent(view));
        var quit = mock(org.bukkit.event.player.PlayerQuitEvent.class);
        when(quit.getPlayer()).thenReturn(admin);
        auditor.onQuit(quit);
        org.junit.jupiter.api.Assertions.assertTrue(active.isEmpty());
    }

    @Test void regionLookupUsesChunkCoordinatesAndRejectsUnownedOrStoppedReads() {
        var world = mock(World.class);
        var regions = mock(RegionScheduler.class);
        when(server.getRegionScheduler()).thenReturn(regions);
        when(admin.getWorld()).thenReturn(world);
        when(world.getMaxHeight()).thenReturn(320);
        var task = ArgumentCaptor.<Runnable>captor();
        var auditor = new PaperContainerAuditor(plugin);
        auditor.trace(admin, new String[]{"-1", "65", "33"});
        verify(regions).execute(eq(plugin), eq(world), eq(-1), eq(2), task.capture());
        verify(world, never()).getBlockAt(anyInt(), anyInt(), anyInt());
        task.getValue().run();
        verify(server).isOwnedByCurrentRegion(world, -1, 2, 1);
        verify(world, never()).isChunkLoaded(anyInt(), anyInt());
        platform.close();
        task.getValue().run();
        verify(world, never()).getBlockAt(anyInt(), anyInt(), anyInt());
    }
}
