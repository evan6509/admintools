package com.echubbuck.admintools.paper;

import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/** The Bukkit implementation runs synchronously on the primary thread. */
class Platform {
    final Plugin plugin;
    volatile boolean stopped;
    private Runnable cancel;

    Platform(Plugin plugin) { this.plugin = plugin; }

    static Platform detect(Plugin plugin) {
        try {
            Class.forName("io.papermc.paper.threadedregions.RegionizedServer", false, plugin.getClass().getClassLoader());
        } catch (ClassNotFoundException ordinaryServer) {
            return new Platform(plugin);
        }
        try {
            return (Platform) Class.forName(Platform.class.getPackageName() + ".FoliaPlatform")
                    .getDeclaredConstructor(Plugin.class).newInstance(plugin);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Cannot initialize Folia scheduling", e);
        }
    }

    boolean regionized() { return false; }
    boolean owns(Player player) { return true; }
    boolean owns(World world, int x, int z) { return true; }

    boolean live(Player player) {
        return !stopped && owns(player) && player.isOnline() && !player.isDead()
                && plugin.getServer().getPlayer(player.getUniqueId()) == player;
    }

    void player(Player player, Runnable action, Runnable retired) {
        if (live(player)) action.run();
        else retired.run();
    }

    void region(World world, int x, int z, Runnable action) { action.run(); }

    void reply(org.bukkit.command.CommandSender sender, Runnable action) {
        if (!stopped) Bukkit.getScheduler().runTask(plugin, () -> {
            if (!stopped && (!(sender instanceof Player player) || live(player))) action.run();
        });
    }

    void start(PaperItemTracker tracker) {
        cancel = repeat(new Runnable() {
            int ticks;
            @Override public void run() {
                if (stopped) return;
                observe(tracker);
                if (++ticks % 120 == 0) tracker.flush();
            }
        });
    }

    Runnable repeat(Runnable tick) {
        return Bukkit.getScheduler().runTaskTimer(plugin, tick, 1L, 5L)::cancel;
    }

    void observe(PaperItemTracker tracker) { tracker.scanNow(); }

    void close() {
        stopped = true;
        if (cancel != null) cancel.run();
    }
}
