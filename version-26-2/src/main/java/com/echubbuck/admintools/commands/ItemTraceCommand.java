package com.echubbuck.admintools.commands;

import com.echubbuck.admintools.AdminToolsMod;
import com.echubbuck.admintools.common.PermissionNodes;
import com.echubbuck.admintools.common.ItemMovementEvent;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.UUID;

public class ItemTraceCommand {
    private static final SimpleDateFormat FMT = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss");
    private static final int PAGE_SIZE = 10;

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("itemtrace")
                .requires(src -> AdminToolsMod.hasAccess(src, PermissionNodes.ITEMTRACE))
                .then(Commands.argument("uid", StringArgumentType.word())
                        .executes(ctx -> execute(ctx.getSource(), StringArgumentType.getString(ctx, "uid"), 1))
                        .then(Commands.argument("page", IntegerArgumentType.integer(1, 100))
                                .executes(ctx -> execute(ctx.getSource(), StringArgumentType.getString(ctx, "uid"),
                                        IntegerArgumentType.getInteger(ctx, "page"))))));
    }

    private static int execute(CommandSourceStack source, String uidArg, int page) {
        UUID uid;
        try {
            uid = UUID.fromString(uidArg);
        } catch (IllegalArgumentException e) {
            source.sendFailure(Component.literal("Invalid UUID: " + uidArg));
            return 0;
        }
        String uidStr = uid.toString();
        var ledger = AdminToolsMod.getItemLedger();
        var server = source.getServer();
        ledger.query(() -> ledger.trace(uidStr, page, PAGE_SIZE), trace -> server.execute(() -> {
            if (AdminToolsMod.hasAccess(source, PermissionNodes.ITEMTRACE)) display(source, uidStr, page, trace);
        }));
        return 1;
    }

    private static int display(CommandSourceStack source, String uidStr, int page,
                               com.echubbuck.admintools.common.ItemLedger.Trace trace) {
        if (trace == null) {
            source.sendFailure(Component.literal("History unavailable. Try again later."));
            return 0;
        }
        var entry = trace.entry();
        var history = trace.history();
        if (entry == null && history.total() == 0 && trace.alerts() == 0) {
            source.sendFailure(Component.literal("No identity found for " + uidStr));
            return 0;
        }

        source.sendSuccess(() -> Component.literal("§6--- Item Trace: " + uidStr + " ---"), false);
        if (entry == null) source.sendSuccess(() -> Component.literal("Archived history. Metadata unavailable."), false);
        else {
            source.sendSuccess(() -> Component.literal("§eItem: §f" + entry.itemId + " §7(" + entry.count + ")"), false);
            source.sendSuccess(() -> Component.literal("§eCreated: §f" + FMT.format(new Date(entry.creationTime))), false);
            source.sendSuccess(() -> Component.literal("§eSource: §f" + entry.creationSource + " §7by " + (entry.creatorName != null ? entry.creatorName : entry.creatorUuid)), false);
            source.sendSuccess(() -> Component.literal("§eOwner: §f" + entry.currentOwner + " §7@" + (entry.currentLocation != null ? entry.currentLocation : "?")), false);
            source.sendSuccess(() -> Component.literal("§eStatus: §f" + entry.status), false);
            if (entry.parents != null && !entry.parents.isEmpty()) {
                source.sendSuccess(() -> Component.literal("§eLineage parents: §f" + String.join(", ", entry.parents)), false);
            }
        }
        int pages = Math.max(1, (history.total() + PAGE_SIZE - 1) / PAGE_SIZE);
        final int requestedPage = page;
        source.sendSuccess(() -> Component.literal("§eMovement history: §7" + history.total()
                + " events, page " + requestedPage + "/" + pages), false);
        for (ItemMovementEvent e : history.events()) {
            source.sendSuccess(() -> Component.literal("  §7" + FMT.format(new Date(e.timestamp())) + " §f" + e.action()
                    + " §7x" + e.count() + " " + (e.from() != null ? e.from() : "-") + " -> " + (e.to() != null ? e.to() : "-")), false);
        }

        final int dupFinal = trace.alerts();
        source.sendSuccess(() -> Component.literal("§eDuplicate alerts: §f" + dupFinal), false);
        return 1;
    }
}
