package com.echubbuck.admintools.antixray.util;

import java.util.ArrayDeque;
import java.util.Queue;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Guard all access with the corresponding vanilla pendingActions lock. */
public final class ActionReadiness {
    private final Queue<BooleanSupplier> conditions = new ArrayDeque<>();
    private boolean flushing;

    public void add(BooleanSupplier condition) { conditions.add(condition); }
    public boolean idle() { return !flushing && conditions.isEmpty(); }

    public <T> void flush(Queue<Consumer<T>> actions, T connection) {
        if (flushing) return;
        flushing = true;
        try {
            while (!conditions.isEmpty() && conditions.element().getAsBoolean()) {
                Consumer<T> action = actions.remove();
                conditions.remove();
                action.accept(connection);
            }
        } finally {
            flushing = false;
        }
    }
}
