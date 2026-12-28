package com.echubbuck.admintools.commands;

import com.echubbuck.admintools.AdminToolsMod;
import com.echubbuck.admintools.common.PermissionNodes;
import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.commands.arguments.item.ItemArgument;
import net.minecraft.commands.arguments.item.ItemInput;

import java.util.function.Predicate;

final class CommandCompat {
    private CommandCompat() {}

    static ArgumentType<String> greedyString() {
        return StringArgumentType.greedyString();
    }

    static ArgumentType<String> word() {
        return StringArgumentType.word();
    }

    static ArgumentType<Integer> integer() {
        return IntegerArgumentType.integer();
    }

    static ArgumentType<Integer> integer(int min, int max) {
        return IntegerArgumentType.integer(min, max);
    }

    static ArgumentType<ItemInput> item(CommandBuildContext context) {
        return ItemArgument.item(context);
    }

    static SuggestionProvider<CommandSourceStack> permissions() {
        return (context, builder) -> SharedSuggestionProvider.suggest(PermissionNodes.VALUES, builder);
    }

    static Predicate<CommandSourceStack> hasAny(String... nodes) {
        return source -> {
            for (String node : nodes) {
                if (AdminToolsMod.hasAccess(source, node)) return true;
            }
            return false;
        };
    }
}
