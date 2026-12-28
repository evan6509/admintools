package com.echubbuck.admintools.commands;

import com.echubbuck.admintools.AdminToolsMod;
import com.echubbuck.admintools.common.PermissionNodes;
import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import net.fabricmc.fabric.api.permission.v1.PermissionContext;
import net.fabricmc.fabric.api.permission.v1.PermissionPredicates;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.IntegerArgument;
import net.minecraft.commands.arguments.StringArgument;
import net.minecraft.commands.arguments.item.ItemArgument;
import net.minecraft.commands.arguments.item.ItemInput;
import net.minecraft.commands.suggestions.SuggestionContext;
import net.minecraft.commands.suggestions.SuggestionProviders;
import net.minecraft.server.level.ServerPlayer;

import java.util.function.Predicate;

final class CommandCompat {
    private CommandCompat() {}

    static ArgumentType<String> greedyString() {
        return StringArgument.greedyString();
    }

    static ArgumentType<String> word() {
        return StringArgument.word();
    }

    static ArgumentType<Integer> integer() {
        return IntegerArgument.integer();
    }

    static ArgumentType<Integer> integer(int min, int max) {
        return IntegerArgument.integer(min, max);
    }

    static ArgumentType<ItemInput> item(CommandBuildContext ignored) {
        return ItemArgument.item();
    }

    static SuggestionProvider<CommandSourceStack> permissions() {
        return SuggestionProviders.serverOnly((server, context, builder) ->
                SuggestionContext.suggest(PermissionNodes.VALUES, builder));
    }

    static Predicate<CommandSourceStack> hasAny(String... nodes) {
        // 26.4 validates predicates and uses separate parse and suggestion contexts.
        // Prefer the executing stack so its permission overrides are respected.
        return PermissionPredicates.custom(context -> {
            CommandSourceStack source = context.get(PermissionContext.COMMAND_SOURCE_STACK);
            if (source == null && context.get(PermissionContext.ENTITY) instanceof ServerPlayer player) {
                source = player.createCommandSourceStack();
            }
            if (source == null) return false;
            for (String node : nodes) {
                if (AdminToolsMod.hasAccess(source, node)) return true;
            }
            return false;
        }, false);
    }
}
