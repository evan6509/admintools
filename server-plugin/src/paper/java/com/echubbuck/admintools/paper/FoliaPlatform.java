package com.echubbuck.admintools.paper;

import io.papermc.paper.threadedregions.scheduler.EntityScheduler;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

final class FoliaPlatform extends Platform {
    private final Set<EntityScheduler> pending = ConcurrentHashMap.newKeySet();

    FoliaPlatform(Plugin plugin) { super(plugin); }

    @Override boolean regionized() { return true; }
    @Override boolean owns(Player player) { return plugin.getServer().isOwnedByCurrentRegion(player); }

    @Override boolean owns(World world, int x, int z) {
        // Include the other half of any double chest at a chunk boundary.
        return plugin.getServer().isOwnedByCurrentRegion(world, x >> 4, z >> 4, 1);
    }

    @Override Runnable repeat(Runnable tick) {
        return plugin.getServer().getGlobalRegionScheduler()
                .runAtFixedRate(plugin, task -> tick.run(), 1L, 5L)::cancel;
    }

    @Override void reply(org.bukkit.command.CommandSender sender, Runnable action) {
        if (stopped) return;
        if (sender instanceof Player player) player(player, action, () -> {});
        else plugin.getServer().getGlobalRegionScheduler().execute(plugin, () -> {
            if (!stopped) action.run();
        });
    }

    @Override void region(World world, int x, int z, Runnable action) {
        if (stopped) return;
        plugin.getServer().getRegionScheduler().execute(plugin, world, x >> 4, z >> 4, () -> {
            if (!stopped) action.run();
        });
    }

    @Override void player(Player player, Runnable action, Runnable retired) {
        // EntityScheduler follows migration. Retirement callbacks only release local state.
        if (stopped || !player.getScheduler().execute(plugin, () -> {
            if (live(player)) action.run();
            else retired.run();
        }, retired, 1L)) retired.run();
    }

    @Override void observe(PaperItemTracker tracker) {
        for (Player player : plugin.getServer().getOnlinePlayers()) {
            EntityScheduler scheduler = player.getScheduler();
            if (!pending.add(scheduler)) continue;
            Runnable release = () -> pending.remove(scheduler);
            player(player, () -> {
                try {
                    tracker.observe(player);
                } finally {
                    release.run();
                }
            }, release);
        }
    }

    @Override void close() {
        super.close();
        pending.clear();
    }
}
