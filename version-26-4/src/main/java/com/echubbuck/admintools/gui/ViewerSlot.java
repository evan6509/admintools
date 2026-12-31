package com.echubbuck.admintools.gui;

import net.minecraft.world.Container;
import net.minecraft.world.inventory.Slot;

/** Container slot in a vanilla chest viewer. */
abstract class ViewerSlot extends Slot {
    ViewerSlot(Container container, int index, int x, int y) {
        super(container, index, x, y, Section.CONTAINER);
    }
}
