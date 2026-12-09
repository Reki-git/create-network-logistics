package dev.createnetworklogistics;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.blockentity.BeaconRenderer;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.InventoryMenu;

final class MechanicalBeaconRenderer {
    private static final ResourceLocation BEAM = ResourceLocation.withDefaultNamespace("textures/entity/beacon_beam.png");
    private static final ResourceLocation GLOW = NetworkContent.id("block/beacon/light");
    private static final Direction[] FACES = Direction.values();

    static void render(PoweredNode node, float partial, PoseStack pose, MultiBufferSource buffers, int light, int overlay) {
        var mc = Minecraft.getInstance();
        var state = node.getBlockState();
        var material = mc.getBlockRenderer().getBlockModel(state).getParticleIcon();
        long tick = node.getLevel() == null ? 0 : node.getLevel().getGameTime();
        var motion = node.beaconMotion;
        float open = motion.opening(partial);
        float height = BeaconMotion.height(open, tick, partial);
        pose.pushPose();
        pose.translate(0.5, height / 16, 0.5);
        pose.scale(1 / 16f, 1 / 16f, 1 / 16f);
        var vertices = buffers.getBuffer(RenderType.entitySolid(InventoryMenu.BLOCK_ATLAS));
        pose.mulPose(Axis.YP.rotationDegrees(motion.rotation(partial)));
        if (open == 0) {
            cube(vertices, pose.last(), material, light, overlay, 10, 0, 0, 0, 0);
        } else {
            // Each octant retains one quadrant of the original material on its outer faces.
            // Outer radius stays 5 px, so even at 45 degrees the tips fit inside the glass.
            float gap = 4 * open;
            float size = 5 - gap / 2;
            float offset = (size + gap) / 2;
            for (int i = 0; i < 8; i++) {
                cube(vertices, pose.last(), material, light, overlay, size, offset,
                        (i & 1) == 0 ? -1 : 1, (i & 2) == 0 ? -1 : 1, (i & 4) == 0 ? -1 : 1);
            }
            var core = mc.getTextureAtlas(InventoryMenu.BLOCK_ATLAS).apply(GLOW);
            cube(vertices, pose.last(), core, LightTexture.FULL_BRIGHT, overlay, gap, 0, 0, 0, 0);
        }
        pose.popPose();
        if (!node.beamHidden() && open > 0 && state.getValue(PoweredDeviceBlock.ACTIVE) && node.getLevel() != null) {
            pose.pushPose();
            pose.translate(0, height / 16, 0);
            BeaconRenderer.renderBeaconBeam(pose, buffers, BEAM, partial, 1, tick,
                    0, 512, 0xFFFFEDAC, 0.090f * open, 0.115f * open);
            pose.popPose();
        }
    }

    private static void cube(VertexConsumer out, PoseStack.Pose pose, TextureAtlasSprite sprite,
                             int light, int overlay, float size, float offset, int sx, int sy, int sz) {
        float half = size / 2;
        for (Direction face : FACES) {
            int nx = face.getStepX(), ny = face.getStepY(), nz = face.getStepZ();
            // Screen-right and screen-down as viewed from outside the face.
            int rx = ny == 0 ? nz : 1, rz = -nx;
            int dy = ny == 0 ? -1 : 0, dz = ny;
            float u0 = offset == 0 ? 0 : (1 + sx * rx + sz * rz) * 0.25f;
            float v0 = offset == 0 ? 0 : (1 + sy * dy + sz * dz) * 0.25f;
            float span = offset == 0 ? 1 : 0.5f;
            for (int i = 0; i < 4; i++) {
                int u = i >= 2 ? 1 : -1;
                int v = i == 1 || i == 2 ? 1 : -1;
                float texU = Math.clamp(u0 + (u > 0 ? span : 0), 0.001f, 0.999f);
                float texV = Math.clamp(v0 + (v > 0 ? span : 0), 0.001f, 0.999f);
                out.addVertex(pose, sx * offset + half * (nx + u * rx),
                                sy * offset + half * (ny + v * dy),
                                sz * offset + half * (nz + u * rz + v * dz))
                        .setColor(-1)
                        .setUv(sprite.getU0() + texU * (sprite.getU1() - sprite.getU0()),
                               sprite.getV0() + texV * (sprite.getV1() - sprite.getV0()))
                        .setOverlay(overlay).setLight(light).setNormal(pose, nx, ny, nz);
            }
        }
    }

    private MechanicalBeaconRenderer() {}
}
