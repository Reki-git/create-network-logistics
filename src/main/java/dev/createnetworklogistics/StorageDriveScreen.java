package dev.createnetworklogistics;

import java.text.NumberFormat;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.renderer.texture.MissingTextureAtlasSprite;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.client.extensions.common.IClientFluidTypeExtensions;
import net.neoforged.neoforge.fluids.FluidStack;

final class StorageDriveScreen extends AbstractContainerScreen<StorageDriveMenu> {
    StorageDriveScreen(StorageDriveMenu menu, Inventory inventory, Component title) {
        super(menu, inventory, title);
        imageHeight = 167;
        inventoryLabelY = 75;
    }

    Rect2i sampleArea() {
        return new Rect2i(leftPos + StorageDriveMenu.SAMPLE_X, topPos + StorageDriveMenu.SAMPLE_Y, 16, 16);
    }

    boolean acceptsSample() { return menu.amount() == 0; }

    void selectSample(ItemStack item, FluidStack fluid) {
        if (acceptsSample()) {
            menu.sendSample(item, fluid);
        }
    }

    @Override
    protected void renderBg(GuiGraphics graphics, float partial, int mouseX, int mouseY) {
        graphics.fill(leftPos, topPos, leftPos + imageWidth, topPos + imageHeight, 0xFF694830);
        graphics.fill(leftPos + 2, topPos + 2, leftPos + imageWidth - 2, topPos + imageHeight - 2, 0xFF382C24);
        graphics.fill(leftPos + 4, topPos + 4, leftPos + imageWidth - 4, topPos + 22, 0xFF755437);
        for (var slot : menu.slots) {
            StockGrid.drawSlot(graphics, leftPos + slot.x - 1, topPos + slot.y - 1, false);
        }
        Rect2i target = sampleArea();
        StockGrid.drawSlot(graphics, target.getX() - 1, target.getY() - 1, target.contains(mouseX, mouseY));
        if (!menu.item().isEmpty()) {
            graphics.renderItem(menu.item(), target.getX(), target.getY());
        } else if (!menu.fluid().isEmpty()) {
            FluidStack fluid = menu.fluid();
            var extension = IClientFluidTypeExtensions.of(fluid.getFluid());
            var texture = extension.getStillTexture(fluid);
            if (texture != null) {
                var sprite = minecraft.getTextureAtlas(InventoryMenu.BLOCK_ATLAS).apply(texture);
                if (!sprite.contents().name().equals(MissingTextureAtlasSprite.getLocation())) {
                    int color = extension.getTintColor(fluid);
                    graphics.blit(target.getX(), target.getY(), 0, 16, 16, sprite, (color >> 16 & 255) / 255f,
                            (color >> 8 & 255) / 255f, (color & 255) / 255f, 1);
                }
            }
        }
    }

    @Override
    protected void renderLabels(GuiGraphics graphics, int mouseX, int mouseY) {
        graphics.drawString(font, title, 8, 9, 0xFFF6DFC1, false);
        graphics.drawString(font, playerInventoryTitle, 8, inventoryLabelY, 0xFFE6CEAB, false);
        var amount = NumberFormat.getIntegerInstance().format(menu.amount());
        boolean liquid = !menu.fluid().isEmpty();
        boolean full = menu.amount() >= (liquid ? StorageDrive.FLUID_LIMIT : StorageDrive.ITEM_LIMIT);
        Component line = menu.empty() ? key("choose") : full ? key("infinite")
                : key(liquid ? "fluid_amount" : "item_amount", amount);
        graphics.drawCenteredString(font, line, imageWidth / 2, 51, 0xFFF6DFC1);
        Component status = key(menu.connected() ? "connected" : "disconnected");
        graphics.drawCenteredString(font, status, imageWidth / 2, 62, menu.connected() ? 0xFF9FE298 : 0xFFC5A084);
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partial) {
        super.render(graphics, mouseX, mouseY, partial);
        renderTooltip(graphics, mouseX, mouseY);
        if (sampleArea().contains(mouseX, mouseY) && menu.getCarried().isEmpty()) {
            Component label = menu.empty() ? key("sample_help") : menu.item().isEmpty()
                    ? menu.fluid().getHoverName() : menu.item().getHoverName();
            if (!menu.empty() && acceptsSample()) {
                graphics.renderComponentTooltip(font, java.util.List.of(label, key("sample_help")), mouseX, mouseY);
            } else {
                graphics.renderTooltip(font, label, mouseX, mouseY);
            }
        }
    }

    @Override
    public boolean mouseClicked(double x, double y, int button) {
        if (sampleArea().contains((int) x, (int) y)) {
            if (!menu.getCarried().isEmpty() && acceptsSample()) {
                menu.sendSample(ItemStack.EMPTY, FluidStack.EMPTY);
            }
            return true;
        }
        return super.mouseClicked(x, y, button);
    }

    private static Component key(String name, Object... args) {
        return Component.translatable("logistics.drive." + name, args);
    }
}
