package com.mikania.hp.mixin;

import com.mikania.hp.HitTracker;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.Hud;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 第二步的 HUD 收口点。
 *
 * 26.2 的 HUD 不再是"立刻画"，而是先做 extract（把要画的东西塞进 GuiRenderState），
 * 再由 GuiRenderer 统一提交。所以这里注入 {@link Hud#extractRenderState} 而不是老版本的
 * Gui#render / GuiGraphics。
 *
 * 注入 TAIL：先让原版把所有 HUD 元素塞完，再补自己的一层，天然画在最上面。
 * F1 隐藏 HUD 时这个方法不会被调用，面板自动跟着隐藏，不用额外判断。
 */
@Mixin(Hud.class)
public class HudMixin {

    @Inject(
            method = "extractRenderState(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/DeltaTracker;)V",
            at = @At("TAIL")
    )
    private void mikania$hitHud(GuiGraphicsExtractor graphics, DeltaTracker deltaTracker, CallbackInfo ci) {
        if (System.getProperty("mikania.hp.prewarm") != null) {
            com.mikania.hp.ArmorDamageTextures.prewarm();
        }
        HitTracker.onFrame();
        HitTracker.render(graphics);
    }
}
