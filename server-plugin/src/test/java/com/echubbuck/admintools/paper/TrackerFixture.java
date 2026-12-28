package com.echubbuck.admintools.paper;

import com.echubbuck.admintools.common.ItemLedger;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.mockito.MockedStatic;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

final class TrackerFixture implements AutoCloseable {
    final MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class);
    final List<Player> online = new ArrayList<>();
    final ItemLedger ledger;
    final PaperItemTracker tracker;
    TrackerFixture(Path dir) {
        bukkit.when(Bukkit::getOnlinePlayers).thenAnswer(call -> online);
        ledger = new ItemLedger(dir.resolve("ledger.json"), dir.resolve("events.jsonl"), dir.resolve("duplicates.jsonl"));
        tracker = new PaperItemTracker(ledger, dir.resolve("state.json"));
    }
    Player player(String name) {
        var p = PaperTestSupport.player(name); online.add(p); return p;
    }
    @Override public void close() { tracker.close(); ledger.close(); bukkit.close(); }
}
