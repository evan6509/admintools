package com.echubbuck.admintools.antixray.mixin;

import io.netty.buffer.ByteBuf;
import com.echubbuck.admintools.antixray.interfaces.IClientboundChunkBatchStartPacket;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.game.ClientboundChunkBatchStartPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(ClientboundChunkBatchStartPacket.class)
public abstract class ClientboundChunkBatchStartPacketMixin implements IClientboundChunkBatchStartPacket {
    @Redirect(
        method = "<clinit>",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/network/codec/StreamCodec;unit(Ljava/lang/Object;)Lnet/minecraft/network/codec/StreamCodec;"
        )
    )
    private static StreamCodec<ByteBuf, ClientboundChunkBatchStartPacket> allowNonSingleton(Object instance) {
        return new StreamCodec<>() {
            @Override
            public ClientboundChunkBatchStartPacket decode(ByteBuf object) {
                return ClientboundChunkBatchStartPacket.INSTANCE;
            }

            @Override
            public void encode(ByteBuf object, ClientboundChunkBatchStartPacket object2) {
                // Codec.unit throws an error if the encoded object is not the supplied singleton instance
            }
        };
    }

    @Unique
    private int antixray$batchSize;

    /** Incremented by obfuscation threads and read, without the lock, by whichever thread flushes the connection. */
    @Unique
    private volatile int antixray$readyPackets;

    @Override
    public void antixray$setBatchSize(int batchSize) {
        this.antixray$batchSize = batchSize;
    }

    @Override
    public synchronized void antixray$notifyChunkReady() {
        antixray$readyPackets++;
    }

    /**
     * We need to delay the chunk batch start packet until all of its packets are ready.
     * This is to ensure that all packets between batch start and end can be sent to the client immediately, allowing
     * the client to correctly calculate its desired batch size.
     */
    @Override
    public boolean isAntixray$ready() {
        return antixray$readyPackets >= antixray$batchSize;
    }
}
