package com.elfmcys.yesstevemodel.client.gui.button;

import com.elfmcys.yesstevemodel.YesSteveModel;
import com.elfmcys.yesstevemodel.client.gui.ISpecialWidget;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.StateSwitchingButton;
import net.minecraft.network.chat.Component;
import net.minecraft.client.gui.components.WidgetSprites;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;

import java.util.function.Consumer;

@OnlyIn(Dist.CLIENT)
public class ConfigCheckBox extends StateSwitchingButton implements ISpecialWidget {

    private static final ResourceLocation location = ResourceLocation.fromNamespaceAndPath(YesSteveModel.MOD_ID, "texture/roulette.png");

    private final Consumer<Boolean> consumer2;

    private final Component component2;

    public ConfigCheckBox(int x, int y, int width, Component component, Consumer<Boolean> consumer) {
        super(x, y, width, 12, false);
        this.component2 = component;
        this.consumer2 = consumer;
        // initTextureValues replaced by WidgetSprites in 1.21.1
        // initTextureValues(0, 0, 128, 12, location);
    }

    public ConfigCheckBox(int x, int y, Component component, Consumer<Boolean> consumer) {
        this(x, y, 115, component, consumer);
    }

    public void renderWidget(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {
        // 1.21.1 的 StateSwitchingButton 必须有 sprites 才会绘制，而移植版把 initTextureValues 注释掉了，
        // 结果勾选框完全不画（只剩文字），点上去看起来毫无反应。这里改成自己画方框 + 勾 + hover 高亮。
        int x = getX();
        int y = getY();
        boolean hovered = this.isHovered() || this.isFocused();
        boolean selected = this.isStateTriggered();

        int borderColor = selected ? 0xFF4ADE80 : (hovered ? 0xFFFFFFFF : 0xFF9A9A9A);
        int innerColor = selected ? 0x804ADE80 : (hovered ? 0x40FFFFFF : 0x30000000);

        guiGraphics.fill(x - 1, y - 1, x + 11, y + 11, innerColor);
        guiGraphics.fill(x - 1, y - 1, x + 11, y, borderColor);
        guiGraphics.fill(x - 1, y + 10, x + 11, y + 11, borderColor);
        guiGraphics.fill(x - 1, y - 1, x, y + 11, borderColor);
        guiGraphics.fill(x + 10, y - 1, x + 11, y + 11, borderColor);
        if (selected) {
            guiGraphics.fill(x + 3, y + 3, x + 7, y + 7, borderColor);
        }

        guiGraphics.drawString(Minecraft.getInstance().font, this.component2, x + 14, y + 2,
                selected ? 0xFFB7FFD0 : (hovered ? 0xFFFFFFFF : 0xFFD0D0D0), false);
    }

    public void onClick(double mouseX, double mouseY) {
        this.isStateTriggered = !this.isStateTriggered;
        this.consumer2.accept(Boolean.valueOf(this.isStateTriggered));
    }
}