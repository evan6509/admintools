package com.echubbuck.admintools.paper;

import ca.spottedleaf.moonrise.common.util.TickThread;
import io.papermc.paper.threadedregions.EntityScheduler.EntitySchedulerTickList;
import io.papermc.paper.threadedregions.scheduler.FoliaEntityScheduler;
import io.papermc.paper.threadedregions.scheduler.FoliaGlobalRegionScheduler;
import org.bukkit.Server;
import org.bukkit.craftbukkit.entity.CraftEntity;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FoliaSchedulerTest {
    @Test void migrationRetirementAndStop() throws Exception {
        var global = new FoliaGlobalRegionScheduler();
        var craft = new CraftEntity();
        var scheduler = new FoliaEntityScheduler(craft);
        var firstRegion = new EntitySchedulerTickList();
        var nextRegion = new EntitySchedulerTickList();
        var plugin = mock(Plugin.class);
        var server = mock(Server.class);
        var player = mock(Player.class);
        var tracker = mock(PaperItemTracker.class);
        var id = UUID.randomUUID();
        when(plugin.isEnabled()).thenReturn(true);
        when(plugin.getServer()).thenReturn(server);
        when(server.getGlobalRegionScheduler()).thenReturn(global);
        doReturn(List.of(player)).when(server).getOnlinePlayers();
        when(server.isOwnedByCurrentRegion(player)).thenAnswer(call -> TickThread.isTickThreadFor(craft.getHandleRaw()));
        when(player.getScheduler()).thenReturn(scheduler);
        when(player.isOnline()).thenReturn(true);
        when(player.getUniqueId()).thenReturn(id);
        when(server.getPlayer(id)).thenReturn(player);
        doAnswer(call -> {
            TickThread.ensureTickThread(craft.getHandleRaw(), "Off-region observation");
            return null;
        }).when(tracker).observe(player);
        var platform = new FoliaPlatform(plugin);
        platform.start(tracker);
        try (var first = Executors.newSingleThreadExecutor(); var next = Executors.newSingleThreadExecutor()) {
            first.submit(() -> {
                craft.getHandleRaw().owner = Thread.currentThread();
                craft.taskScheduler.registerTo(firstRegion);
            }).get();
            for (int i = 0; i < 11; i++) global.tick();
            assertEquals(1, firstRegion.getAllSchedulers().length);
            verifyNoInteractions(tracker);
            verify(player, never()).isOnline();
            assertThrows(IllegalStateException.class, craft.taskScheduler::executeTick);
            next.submit(() -> {
                craft.getHandleRaw().owner = Thread.currentThread();
                craft.taskScheduler.registerTo(nextRegion);
                for (var task : nextRegion.getAllSchedulers()) task.executeTick();
            }).get();
            assertEquals(0, firstRegion.getAllSchedulers().length);
            verify(tracker, times(1)).observe(player);
            for (int i = 0; i < 5; i++) global.tick();
            assertEquals(1, nextRegion.getAllSchedulers().length);
            next.submit(() -> {
                craft.getHandleRaw().owner = null;
                craft.taskScheduler.retire();
            }).get();
            assertTrue(craft.taskScheduler.isRetiredOffThread());
            assertEquals(0, nextRegion.getAllSchedulers().length);
            for (int i = 0; i < 5; i++) global.tick();
            verifyNoMoreInteractions(tracker);
            platform.close();
            clearInvocations(server);
            for (int i = 0; i < 5; i++) global.tick();
            verify(server, never()).getOnlinePlayers();
        }
    }
}
