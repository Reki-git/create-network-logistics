package dev.createnetworklogistics;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.simibubi.create.foundation.blockEntity.renderer.SmartBlockEntityRenderer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.InventoryMenu;

final class StorageBusRenderer extends SmartBlockEntityRenderer<PassiveNode> {
    private static final ResourceLocation RAIL = NetworkContent.id("block/storage/bus_rail");
    private static final ResourceLocation CAP = NetworkContent.id("block/storage/bus_faces");

    StorageBusRenderer(BlockEntityRendererProvider.Context context) {
        super(context);
    }

    @Override
    protected void renderSafe(PassiveNode node, float partialTick, PoseStack pose, MultiBufferSource buffers,
                              int light, int overlay) {
        super.renderSafe(node, partialTick, pose, buffers, light, overlay);
        var state = node.getBlockState();
        var level = node.getLevel();
        if (!(state.getBlock() instanceof StorageBusBlock) || level == null) {
            return;
        }
        var pos = node.getBlockPos();
        for (Direction side : Direction.values()) {
            if (!state.getValue(StorageConnections.property(side)) || !level.hasChunkAt(pos.relative(side))) {
                continue;
            }
            double recess = StorageBusBlock.endpointRecess(level, pos, side);
            if (recess <= 0) {
                continue;
            }
            var atlas = Minecraft.getInstance().getTextureAtlas(InventoryMenu.BLOCK_ATLAS);
            var rail = atlas.apply(RAIL);
            var cap = atlas.apply(CAP);
            pose.pushPose();
            pose.translate(0.5 + side.getStepX() * 0.5, 0.5 + side.getStepY() * 0.5, 0.5 + side.getStepZ() * 0.5);
            pose.mulPose(side.getRotation());
            drawSleeve(buffers.getBuffer(RenderType.entitySolid(InventoryMenu.BLOCK_ATLAS)), pose.last(),
                    rail, cap, (float) recess, light, overlay);
            pose.popPose();
        }
    }

    private static void drawSleeve(VertexConsumer out, PoseStack.Pose pose, TextureAtlasSprite rail,
                                   TextureAtlasSprite cap, float length, int light, int overlay) {
        for (Direction face : Direction.values()) {
            // The base of the sleeve meets the existing arm's end face.
            if (face == Direction.DOWN) {
                continue;
            }
            int nx = face.getStepX(), ny = face.getStepY(), nz = face.getStepZ();
            int rightX = ny == 0 ? nz : 1, rightZ = -nx;
            int downY = ny == 0 ? -1 : 0, downZ = ny;
            TextureAtlasSprite sprite = face == Direction.UP ? cap : rail;
            float uSpan = face == Direction.UP ? 0.25f : 0.5f;
            float vSpan = face == Direction.UP ? 0.25f : length;
            for (int vertex = 0; vertex < 4; vertex++) {
                int u = vertex >= 2 ? 1 : -1;
                int v = vertex == 1 || vertex == 2 ? 1 : -1;
                out.addVertex(pose, (nx + u * rightX) * 0.25f, (1 + ny + v * downY) * length * 0.5f,
                                (nz + u * rightZ + v * downZ) * 0.25f)
                        .setColor(-1).setUv(u > 0 ? sprite.getU(uSpan) : sprite.getU0(),
                                v > 0 ? sprite.getV(vSpan) : sprite.getV0())
                        .setOverlay(overlay).setLight(light).setNormal(pose, nx, ny, nz);
            }
        }
    }
}
