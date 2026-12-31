package com.echubbuck.admintools.antixray.mixin;

import com.echubbuck.admintools.antixray.util.ActionReadiness;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFutureListener;
import com.echubbuck.admintools.antixray.util.Util;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.Packet;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import java.util.Queue;
import java.util.function.Consumer;

@Mixin(Connection.class)
public abstract class ConnectionMixin {

    @Unique
    private final ActionReadiness antiXray$readiness = new ActionReadiness();
    @Shadow
    private Channel channel;
    @Shadow
    @Final
    private Queue<Consumer<Connection>> pendingActions;

    @Shadow
    protected abstract void sendPacket(Packet<?> $$0, ChannelFutureListener $$1, boolean $$2);

    /**
     * @author Drex
     * @reason Wait for chunk packets to be ready (fully obfuscated)
     */
    @Overwrite
    private void flushQueue() {
        if (this.channel == null || !this.channel.isOpen()) return;
        synchronized (pendingActions) {
            antiXray$readiness.flush(pendingActions, (Connection) (Object) this);
        }
    }

    @Redirect(
        method = "send(Lnet/minecraft/network/protocol/Packet;Lio/netty/channel/ChannelFutureListener;Z)V",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/network/Connection;sendPacket(Lnet/minecraft/network/protocol/Packet;Lio/netty/channel/ChannelFutureListener;Z)V"
        )
    )
    public void redirectSendPacket(Connection instance, Packet<?> packet, ChannelFutureListener listener, boolean flush) {
        synchronized (pendingActions) {
            if (antiXray$readiness.idle() && Util.isReady(packet)) {
                sendPacket(packet, listener, flush);
            } else {
                pendingActions.add(connection -> sendPacket(packet, listener, flush));
                antiXray$readiness.add(() -> Util.isReady(packet));
            }
        }
    }

    @WrapOperation(
        method = "send(Lnet/minecraft/network/protocol/Packet;Lio/netty/channel/ChannelFutureListener;Z)V",
        at = @At(
            value = "INVOKE",
            target = "Ljava/util/Queue;add(Ljava/lang/Object;)Z"
        )
    )
    public <E> boolean addToActionReadyQueue(Queue<E> instance, E e, Operation<Boolean> original, Packet<?> packet) {
        synchronized (this.pendingActions) {
            boolean added = original.call(instance, e);
            if (added) antiXray$readiness.add(() -> Util.isReady(packet));
            return added;
        }
    }

    @WrapOperation(
        method = {"flushChannel", "runOnceConnected"},
        at = @At(
            value = "INVOKE",
            target = "Ljava/util/Queue;add(Ljava/lang/Object;)Z"
        )
    )
    public <E> boolean addToActionReadyQueue(Queue<E> instance, E e, Operation<Boolean> original) {
        synchronized (this.pendingActions) {
            boolean added = original.call(instance, e);
            if (added) antiXray$readiness.add(() -> true);
            return added;
        }
    }

}
