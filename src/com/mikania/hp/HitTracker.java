package com.mikania.hp;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Util;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.projectile.FishingHook;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3x2fStack;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 第二步：弹射物命中后，在左下角显示对手血量。
 *
 * 判断思路（全部只读，不发包）：
 *  1. 每帧记录"我自己发射的弹射物"最近的位置（{@link Projectile#getOwner()} 在客户端可用，
 *     因为原版 {@code Projectile#recreateFromPacket} 会用 packet.getData() 把 owner 还原回来）。
 *  2. 每帧比对场上每个生物的血量，掉血 = 受到伤害。
 *  3. 掉血的那一刻，如果 800ms 内有过我自己的弹射物经过它身边（6 格内），
 *     就认定是"我的弹射物打中了它"，把它的 HP 记成当前显示目标。
 *
 * 用轮询血量差而不是解析血量数据包：不依赖 SynchedEntityData 的字段 id，
 * 以后版本改了包结构也不会挂；而且生物死亡/离场后还能用最后一次快照继续显示。
 */
public final class HitTracker {

    /** 弹射物位置样本保留时长（毫秒）。 */
    private static final long TRAIL_MS = 800L;
    /** 判定"打中"的位置容差（格）。箭一帧能飞 2~3 格，所以放宽到 6。 */
    private static final double HIT_RADIUS = 6.0D;
    private static final double HIT_RADIUS_SQ = HIT_RADIUS * HIT_RADIUS;
    /** 面板停留时长。 */
    private static final long HOLD_MS = 5000L;
    /** 最后 600ms 淡出。 */
    private static final long FADE_MS = 600L;
    /** 血量快照的过期时间，防止 id 复用。 */
    private static final long SNAPSHOT_MS = 8000L;

    /** 数字的字号倍率（原版行高 9px）。 */
    private static final float TEXT_SCALE = 0.75F;
    /** 原版 Font 行高。 */
    private static final float FONT_LINE_HEIGHT = 9.0F;
    /** 离屏幕左边 / 底边的距离。 */
    private static final float MARGIN_LEFT = 4.0F;
    private static final float MARGIN_BOTTOM = 4.0F;

    // 弹射物轨迹：实体 id -> 样本
    private static final Map<Integer, ProjSample> TRAIL = new HashMap<>();
    // 生物血量快照：实体 id -> (血量, 最后见到的时间)
    private static final Map<Integer, HealthSnapshot> SNAPSHOTS = new HashMap<>();

    // 当前显示的目标
    private static int targetId = -1;
    private static Component targetName = Component.empty();
    private static float targetHealth;
    private static float targetMaxHealth;
    private static long visibleUntil;

    /** 调试用：-Dmikania.hp.demo=true 时左下角常驻一个假目标，用来检查排版。 */
    private static final boolean DEMO = Boolean.getBoolean("mikania.hp.demo");
    private static final org.slf4j.Logger LOGGER = org.slf4j.LoggerFactory.getLogger("mikania_hp");

    private HitTracker() {
    }

    /** HUD 每帧调用一次：先采样，再决定要不要画。 */
    public static void onFrame() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) {
            clear();
            return;
        }
        long now = Util.getMillis();
        dropExpiredTrail(now);

        for (Entity entity : mc.level.entitiesForRendering()) {
            if (entity instanceof Projectile projectile) {
                // 鱼漂：0 伤害，而且在水里会一直晃，"静止就不算"挡不住它，直接排除
                if (projectile instanceof FishingHook) {
                    continue;
                }
                // 只认自己射的：别人的箭打中对手不该弹出来
                if (projectile.getOwner() == mc.player && !projectile.isRemoved()) {
                    Vec3 position = entity.position();
                    ProjSample previous = TRAIL.get(entity.getId());
                    // 只有真的在动才刷新样本时间。
                    // 否则插在地上的箭、窝在水里的鱼漂会被一直当成"刚刚飞过去"，
                    // 附近随便哪个生物被烧一下就会误判成自己打中的。
                    if (previous == null || previous.position.distanceToSqr(position) > 0.0025D) {
                        TRAIL.put(entity.getId(), new ProjSample(position, now));
                    }
                }
                continue;
            }
            if (!(entity instanceof LivingEntity living) || living == mc.player) {
                continue;
            }
            int id = entity.getId();
            float health = living.getHealth();
            HealthSnapshot previous = SNAPSHOTS.get(id);
            if (previous == null) {
                SNAPSHOTS.put(id, new HealthSnapshot(health, now));
            } else {
                if (health < previous.health - 0.01F && mikania$nearMyProjectile(living)) {
                    registerHit(living, now);
                }
                previous.health = health;
                previous.seenAt = now;
            }
        }

        // 顺手清掉久没见到的快照，避免实体 id 被复用时误判
        Iterator<Map.Entry<Integer, HealthSnapshot>> it = SNAPSHOTS.entrySet().iterator();
        while (it.hasNext()) {
            if (now - it.next().getValue().seenAt > SNAPSHOT_MS) {
                it.remove();
            }
        }

        if (targetId != -1 && now > visibleUntil && !DEMO) {
            targetId = -1;
        }

        if (DEMO) {
            targetId = -2;
            targetName = Component.literal("Demo 僵尸");
            targetHealth = 13.0F;
            targetMaxHealth = 20.0F;
            visibleUntil = now + 1000L;
        }
    }

    /** 左下角：只剩一个数字。 */
    public static void render(GuiGraphicsExtractor graphics) {
        Minecraft mc = Minecraft.getInstance();
        if (targetId == -1 || mc.level == null || mc.player == null) {
            return;
        }
        long now = Util.getMillis();
        if (now > visibleUntil) {
            return;
        }

        // 目标还在就实时读血量，死了/走了就用最后一次快照
        Entity current = mc.level.getEntity(targetId);
        if (current instanceof LivingEntity living) {
            targetHealth = living.getHealth();
            targetMaxHealth = living.getMaxHealth();
        }

        float ratio = targetMaxHealth <= 0.0F ? 0.0F : Math.max(0.0F, Math.min(1.0F, targetHealth / targetMaxHealth));
        int color = ratio > 0.66F ? 0x55FF55 : (ratio > 0.33F ? 0xFFFF55 : 0xFF5555);

        long remaining = visibleUntil - now;
        int alpha = remaining < FADE_MS ? (int) (255L * remaining / FADE_MS) : 255;
        if (alpha <= 4) {
            return;
        }

        // 只剩数字：左下角贴边，0.75 倍字号，带阴影；颜色仍按血量比例变化
        String text = String.format(Locale.ROOT, "%.1f", targetHealth);
        Matrix3x2fStack pose = graphics.pose();
        pose.pushMatrix();
        pose.translate(MARGIN_LEFT, graphics.guiHeight() - MARGIN_BOTTOM - FONT_LINE_HEIGHT * TEXT_SCALE);
        pose.scale(TEXT_SCALE, TEXT_SCALE);
        graphics.text(mc.font, text, 0, 0, argb(alpha, color), true);
        pose.popMatrix();
    }

    private static void registerHit(LivingEntity living, long now) {
        targetId = living.getId();
        targetName = living.getDisplayName();
        targetHealth = living.getHealth();
        targetMaxHealth = living.getMaxHealth();
        visibleUntil = now + HOLD_MS;
        LOGGER.info("[MikaniaHP] projectile hit -> {} {}/{}", targetName.getString(), targetHealth, targetMaxHealth);
    }

    private static boolean mikania$nearMyProjectile(LivingEntity living) {
        if (TRAIL.isEmpty()) {
            return false;
        }
        Vec3 center = living.position().add(0.0D, living.getBbHeight() * 0.5D, 0.0D);
        for (ProjSample sample : TRAIL.values()) {
            if (sample.position.distanceToSqr(center) <= HIT_RADIUS_SQ) {
                return true;
            }
        }
        return false;
    }

    private static void dropExpiredTrail(long now) {
        Iterator<Map.Entry<Integer, ProjSample>> it = TRAIL.entrySet().iterator();
        while (it.hasNext()) {
            if (now - it.next().getValue().time > TRAIL_MS) {
                it.remove();
            }
        }
    }

    private static void clear() {
        TRAIL.clear();
        SNAPSHOTS.clear();
        targetId = -1;
    }

    private static int argb(int alpha, int rgb) {
        return ((alpha & 0xFF) << 24) | (rgb & 0xFFFFFF);
    }

    private static final class ProjSample {
        final Vec3 position;
        final long time;

        ProjSample(Vec3 position, long time) {
            this.position = position;
            this.time = time;
        }
    }

    private static final class HealthSnapshot {
        float health;
        long seenAt;

        HealthSnapshot(float health, long seenAt) {
            this.health = health;
            this.seenAt = seenAt;
        }
    }
}
