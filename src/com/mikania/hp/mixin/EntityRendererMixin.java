package com.mikania.hp.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityAttachment;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Locale;

/**
 * Mikania HP —— 第一步：所有生物头顶血量（26.2）。
 *
 * 为什么不用 shouldShowName / getNameTag：
 * 26.2 里 shouldShowName 被 LivingEntityRenderer、MobRenderer、AvatarRenderer 逐层 @Override，
 * 还有 Team 可见性、customName、crosshairPickEntity、Avatar.shouldShowName() 等一堆附加条件，
 * 想靠“在基类强制返回 true”覆盖干净是不可能的 —— 只要有一个子类不认账，那类生物就整片不显示。
 * 而且距离上限已经变成实体属性 Attributes.NAME_TAG_DISTANCE / BELOW_NAME_DISTANCE，
 * 每个生物都可能不一样，硬编码 32 格同样会漏。
 *
 * 改成唯一收口点：EntityRenderer#extractNameTags(Entity, EntityRenderState, float, double, double)
 *   —— 它是 protected final，任何子类都改不了它，而所有实体（玩家、怪物、动物、Boss、盔甲架）
 *     都是在这一处把名字写进 EntityRenderState.nameTag 的（调用点：EntityRenderer#extractRenderState）。
 * 所以只要在这一处写完后再补一刀，覆盖范围就天然是“所有生物”，以后加新生物也不用改代码。
 *
 * 渲染侧完全走原版：submitNameDisplay 只在 state.nameTag != null 时提交，
 * 光照、遮挡、距离缩放、第三人称、Sodium / Iris 全都不用管。
 *
 * 纯客户端只读：只用客户端已经同步过来的 LivingEntity#getHealth()，不发包、不改任何数据。
 */
@Mixin(EntityRenderer.class)
public abstract class EntityRendererMixin {

    /** 超过这个距离就不加血量（不影响远处原本就有自定义名的名牌）。 */
    private static final double MIKANIA_MAX_DISTANCE = 64.0D;
    private static final double MIKANIA_MAX_DISTANCE_SQ = MIKANIA_MAX_DISTANCE * MIKANIA_MAX_DISTANCE;

    /** 全绿阈值 / 黄色阈值。 */
    private static final float MIKANIA_GREEN_ABOVE = 0.66F;
    private static final float MIKANIA_YELLOW_ABOVE = 0.33F;

    /**
     * 收口点：原版刚算完 nameTag / nameTagAttachment，这里统一补血量。
     * 描述符来自 26.2 的 javap：extractNameTags(Entity, EntityRenderState, float, double, double)V
     */
    @Inject(
            method = "extractNameTags(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/client/renderer/entity/state/EntityRenderState;FDD)V",
            at = @At("TAIL")
    )
    private void mikania$appendHealthToNameTag(Entity entity,
                                               EntityRenderState state,
                                               float tickDelta,
                                               double nameTagDistance,
                                               double belowNameDistance,
                                               CallbackInfo ci) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) {
            return;
        }
        if (!(entity instanceof LivingEntity living)) {
            return;
        }
        // 盔甲架没有血量语义，跳过
        if (living instanceof ArmorStand) {
            return;
        }
        // 隐身的对手原版本就不该被点出来（自己嗑隐身药也一样）
        if (living.isInvisible()) {
            return;
        }
        if (living.getMaxHealth() <= 0.0F) {
            return;
        }
        // 自己：第一人称看不到自己，第三人称（F5）才显示，用来验证玩家这条渲染链
        boolean self = living == mc.player;
        if (self && mc.options.getCameraType().isFirstPerson()) {
            return;
        }
        if (state.distanceToCameraSq > MIKANIA_MAX_DISTANCE_SQ) {
            return;
        }

        // 名字牌挂点：原版在 show == true 时已经算过，show == false 时这里是空的，必须补。
        // 挂点为空会让 submitNameTag 拿到 null 的 Vec3，所以这里一定要给一个非空值。
        if (state.nameTagAttachment == null) {
            Vec3 attachment = living.getAttachments()
                    .getNullable(EntityAttachment.NAME_TAG, 0, living.getYRot(tickDelta));
            if (attachment == null) {
                // 该生物没有 NAME_TAG 挂点时的兜底：头顶上方
                attachment = new Vec3(0.0D, living.getBbHeight() + 0.45D, 0.0D);
            }
            state.nameTagAttachment = attachment;
        }

        state.nameTag = mikania$withHealth(state.nameTag, living);
    }

    /**
     * 最后一道保险：万一有哪个状态带着 nameTag 却没有挂点（原版自己也会踩到），
     * 在提交渲染前补成零向量，避免 submitNameTag 里空指针。
     */
    @Inject(
            method = "submitNameDisplay(Lnet/minecraft/client/renderer/entity/state/EntityRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V",
            at = @At("HEAD")
    )
    private void mikania$guardNullAttachment(EntityRenderState state,
                                             PoseStack poseStack,
                                             SubmitNodeCollector collector,
                                             CameraRenderState cameraRenderState,
                                             CallbackInfo ci) {
        if (state.nameTag != null && state.nameTagAttachment == null) {
            state.nameTagAttachment = Vec3.ZERO;
        }
    }

    /** 名字 + 血量；血量为空名字时只留血量。 */
    private static Component mikania$withHealth(Component base, LivingEntity living) {
        float health = Math.max(0.0F, living.getHealth());
        float max = living.getMaxHealth();
        float ratio = health / max;
        String color = ratio > MIKANIA_GREEN_ABOVE ? "\u00a7a"
                : (ratio > MIKANIA_YELLOW_ABOVE ? "\u00a7e" : "\u00a7c");
        String value = String.format(Locale.ROOT, "%.1f", health);

        MutableComponent tag = base == null ? Component.empty() : base.copy();
        tag.append(Component.literal(" \u00a78["));
        tag.append(Component.literal(color + value));
        tag.append(Component.literal("\u00a78]"));
        return tag;
    }
}
