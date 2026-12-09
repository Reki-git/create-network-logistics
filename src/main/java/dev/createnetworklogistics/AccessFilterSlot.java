package dev.createnetworklogistics;

import com.simibubi.create.foundation.blockEntity.behaviour.ValueBoxTransform;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.Vec3;

final class AccessFilterSlot extends ValueBoxTransform.Sided {
    AccessFilterSlot() {
        scale = 0.32f;
    }

    @Override
    protected Vec3 getSouthLocation() {
        // Both existing textures put the filter recess at the centre of their face.
        return new Vec3(0.5, 0.5, 1.001);
    }

    @Override
    protected boolean isSideActive(BlockState state, Direction side) {
        Direction rear = state.getValue(BlockStateProperties.FACING);
        Direction top = switch (rear) {
            case DOWN -> Direction.NORTH;
            case UP -> Direction.SOUTH;
            default -> Direction.UP;
        };
        return side == rear.getOpposite() || side == top;
    }
}
