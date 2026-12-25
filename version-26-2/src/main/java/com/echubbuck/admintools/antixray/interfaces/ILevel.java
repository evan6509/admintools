package com.echubbuck.admintools.antixray.interfaces;

import com.echubbuck.admintools.antixray.util.controller.ChunkPacketBlockController;

public interface ILevel {

    void initValues();

    ChunkPacketBlockController getChunkPacketBlockController();

    void setChunkPacketBlockController(ChunkPacketBlockController controller);

}
