package com.echubbuck.admintools.antixray.interfaces;

public interface IClientboundChunkBatchStartPacket extends IPacket {

    void antixray$setBatchSize(int batchSize);

    void antixray$notifyChunkReady();

}
