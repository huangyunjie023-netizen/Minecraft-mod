package com.mikania.hp.mixin;

import com.mikania.hp.ArmorDamageTextures;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.model.Model;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.layers.EquipmentLayerRenderer;
import net.minecraft.client.resources.model.EquipmentClientInfo;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.equipment.EquipmentAsset;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.function.Function;

/**
 * 第三步的收口点：把护甲贴图按耐久换成 _worn / _critical。
 *
 * 26.2 里护甲贴图的解析只有一处：
 *
 *   tex = customTexture != null
 *           ? customTexture
 *           : layerTextureLookup.apply(new LayerTextureKey(layerType, layer));
 *   ...
 *   RenderTypes.armorCutoutNoCull(tex);
 *
 * 这个 apply 是 java.util.function.Function 的接口调用，@Redirect 它（ordinal = 0，
 * 本方法里的第一个 apply 就是护甲贴图，后面那个是盔甲纹饰 trim 的 sprite 查找，不能动）。
 *
 * ItemStack 用 ThreadLocal 传：@Inject HEAD 记下，RETURN 清掉。
 * 不想给 @Redirect 追加一堆"捕获外层参数"，签名越短越不容易出错。
 */
@Mixin(EquipmentLayerRenderer.class)
public class EquipmentLayerRendererMixin {

    private static final String RENDER_LAYERS =
            "renderLayers(Lnet/minecraft/client/resources/model/EquipmentClientInfo$LayerType;"
                    + "Lnet/minecraft/resources/ResourceKey;"
                    + "Lnet/minecraft/client/model/Model;"
                    + "Ljava/lang/Object;"
                    + "Lnet/minecraft/world/item/ItemStack;"
                    + "Lcom/mojang/blaze3d/vertex/PoseStack;"
                    + "Lnet/minecraft/client/renderer/SubmitNodeCollector;"
                    + "I"
                    + "Lnet/minecraft/resources/Identifier;"
                    + "II)V";

    @Inject(method = RENDER_LAYERS, at = @At("HEAD"))
    private void mikania$captureStack(EquipmentClientInfo.LayerType layerType,
                                      ResourceKey<EquipmentAsset> asset,
                                      Model<?> model,
                                      Object renderState,
                                      ItemStack stack,
                                      PoseStack poseStack,
                                      SubmitNodeCollector collector,
                                      int lightCoords,
                                      Identifier customTexture,
                                      int outlineColor,
                                      int baseColor,
                                      CallbackInfo ci) {
        ArmorDamageTextures.CURRENT.set(stack);
    }

    @Inject(method = RENDER_LAYERS, at = @At("RETURN"))
    private void mikania$clearStack(EquipmentClientInfo.LayerType layerType,
                                    ResourceKey<EquipmentAsset> asset,
                                    Model<?> model,
                                    Object renderState,
                                    ItemStack stack,
                                    PoseStack poseStack,
                                    SubmitNodeCollector collector,
                                    int lightCoords,
                                    Identifier customTexture,
                                    int outlineColor,
                                    int baseColor,
                                    CallbackInfo ci) {
        ArmorDamageTextures.CURRENT.remove();
    }

    @Redirect(method = RENDER_LAYERS,
            at = @At(value = "INVOKE",
                    target = "Ljava/util/function/Function;apply(Ljava/lang/Object;)Ljava/lang/Object;",
                    ordinal = 0))
    private Object mikania$swapTexture(Function function, Object key) {
        Object texture = function.apply(key);
        if (texture instanceof Identifier id) {
            return ArmorDamageTextures.resolve(id, ArmorDamageTextures.CURRENT.get());
        }
        return texture;
    }
}
