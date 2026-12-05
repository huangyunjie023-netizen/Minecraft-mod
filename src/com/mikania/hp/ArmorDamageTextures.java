package com.mikania.hp;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.world.item.ItemStack;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.InputStream;
import java.util.HashSet;
import java.util.Locale;
import java.util.Optional;
import java.util.Random;
import java.util.Set;

/**
 * 第三步：对手穿在身上的护甲按耐久显示破损。
 *
 * 26.2 的护甲贴图不在物品模型里，而是按"装备材质"解析：
 *   EquipmentLayerRenderer#renderLayers 里
 *     tex = customTexture != null ? customTexture : layerTextureLookup.apply(new LayerTextureKey(layerType, layer))
 *     RenderTypes.armorCutoutNoCull(tex)
 * 于是只剩一个能同时看到"贴图 id"和"ItemStack"的地方 —— 那个 Function.apply 的返回值。
 * 用 @Redirect 把它换成带 _worn / _critical 的 id 就完事。
 *
 * 贴图从哪来：
 *   1) 材质包里自己画了 xxx_worn.png / xxx_critical.png → 直接用（美术可以覆盖）
 *   2) 没有 → 运行时拿原贴图算一张出来，注册进 TextureManager
 * 这样 mod 不依赖任何资源包也能用，材质包想接管也可以。
 */
public final class ArmorDamageTextures {

    private static final Logger LOGGER = LoggerFactory.getLogger("mikania_hp");

    /** 只处理人体护甲（含小号、护腿），马甲/狼甲走别的图层。 */
    private static final String EQUIPMENT_PREFIX = "textures/entity/equipment/humanoid";

    /** 剩余耐久比例低于这个值 → 磨损；再低于下一个 → 破损。 */
    private static final float WORN_BELOW = 0.40F;
    private static final float CRITICAL_BELOW = 0.15F;

    /** 当前正在渲染的那件护甲（renderLayers 里设好，redirect 里读）。 */
    public static final ThreadLocal<ItemStack> CURRENT = new ThreadLocal<>();

    /** 已经注册过的 id，避免重复 register 抛异常。 */
    private static final Set<Identifier> REGISTERED = new HashSet<>();

    private ArmorDamageTextures() {
    }

    /** 把原贴图 id 换成对应损坏阶段的 id；不需要换就原样返回。 */
    public static Identifier resolve(Identifier base, ItemStack stack) {        if (base == null || stack == null || stack.isEmpty() || !stack.isDamageableItem()) {
            return base;
        }
        int max = stack.getMaxDamage();
        if (max <= 0) {
            return base;
        }
        float ratio = 1.0F - (float) stack.getDamageValue() / (float) max;
        boolean critical;
        if (ratio <= CRITICAL_BELOW) {
            critical = true;
        } else if (ratio <= WORN_BELOW) {
            critical = false;
        } else {
            return base;
        }

        String path = base.getPath();
        if (!path.startsWith(EQUIPMENT_PREFIX) || !path.endsWith(".png")) {
            return base;
        }
        String stage = critical ? "_critical" : "_worn";
        Identifier wanted = Identifier.fromNamespaceAndPath(base.getNamespace(),
                path.substring(0, path.length() - 4) + stage + ".png");

        // 1) 材质包自带 → 直接用
        if (hasTextureFile(wanted)) {
            return wanted;
        }
        // 2) 运行时生成
        Identifier generated = generate(base, wanted, critical);
        return generated != null ? generated : base;
    }

    private static boolean hasTextureFile(Identifier textureId) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.getResourceManager() == null) {
            return false;
        }
        return mc.getResourceManager().getResource(toResourcePath(textureId)).isPresent();
    }

    /** 贴图 id 的 path 已经是 "textures/…" 了，别再加一遍前缀。 */
    private static Identifier toResourcePath(Identifier textureId) {
        String path = textureId.getPath();
        return textureId.withPath(path.startsWith("textures/") ? path : "textures/" + path);
    }

    private static synchronized Identifier generate(Identifier base, Identifier wanted, boolean critical) {
        if (REGISTERED.contains(wanted)) {
            return wanted;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.getResourceManager() == null || mc.getTextureManager() == null) {
            return null;
        }
        Identifier source = toResourcePath(base);
        Optional<Resource> resource = mc.getResourceManager().getResource(source);
        if (resource.isEmpty()) {
            return null;
        }
        try (InputStream in = resource.get().open()) {
            NativeImage original = NativeImage.read(in);
            NativeImage damaged = damage(original, critical, base.getPath());
            original.close();
            DynamicTexture texture = new DynamicTexture(() -> "mikania_hp:" + wanted.getPath(), damaged);
            texture.upload();
            TextureManager manager = mc.getTextureManager();
            manager.register(wanted, texture);
            REGISTERED.add(wanted);
            LOGGER.info("[MikaniaHP] armor damage texture ready: {}", wanted);
            return wanted;
        } catch (Exception e) {
            LOGGER.warn("[MikaniaHP] failed to build armor damage texture for {}", base, e);
            return null;
        }
    }

    /**
     * 生成损坏版贴图：整体压暗 + 若干条随机游走的裂纹；破损阶段再多挖几个洞。
     * 全程用 ABGR 的 int 表示，不碰 getPixel/setPixel 那种含义暧昧的接口。
     */
    static NativeImage damage(NativeImage src, boolean critical, String seedSource) {
        int width = src.getWidth();
        int height = src.getHeight();
        int[] pixels = src.getPixelsABGR().clone();

        float scale = critical ? 0.58F : 0.80F;
        for (int i = 0; i < pixels.length; i++) {
            int color = pixels[i];
            if ((color >>> 24) == 0) {
                continue;
            }
            int a = color >>> 24;
            int r = (int) (((color) & 0xFF) * scale);
            int g = (int) (((color >>> 8) & 0xFF) * scale);
            int b = (int) (((color >>> 16) & 0xFF) * scale);
            pixels[i] = (a << 24) | (b << 16) | (g << 8) | r;
        }

        Random random = new Random(seedSource.hashCode() * 31L + (critical ? 7 : 3));

        // 先把所有不透明像素列出来：裂纹只从这些位置起步，
        // 否则随机点一下经常落在透明区，裂纹全打空（第一版就是这样，几乎看不出来）。
        int[] opaque = new int[pixels.length];
        int opaqueCount = 0;
        for (int i = 0; i < pixels.length; i++) {
            if ((pixels[i] >>> 24) > 8) {
                opaque[opaqueCount++] = i;
            }
        }

        int crackCount = critical ? 20 : 9;
        int minLength = critical ? 9 : 6;
        int maxLength = critical ? 18 : 11;

        if (opaqueCount > 0) {
            for (int c = 0; c < crackCount; c++) {
                int start = opaque[random.nextInt(opaqueCount)];
                int x = start % width;
                int y = start / width;
                int length = minLength + random.nextInt(maxLength - minLength + 1);
                int dx = random.nextBoolean() ? 1 : -1;
                int dy = random.nextInt(3) - 1;
                for (int step = 0; step < length; step++) {
                    paintCrack(pixels, width, height, x, y, critical, random);
                    if (random.nextInt(3) == 0) {
                        dy = random.nextInt(3) - 1;
                    }
                    if (random.nextInt(5) == 0) {
                        dx = -dx;
                    }
                    x += dx;
                    y += dy;
                    if (x < 0 || x >= width || y < 0 || y >= height) {
                        break;
                    }
                }
            }
        }

        NativeImage out = new NativeImage(width, height, false);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                out.setPixelABGR(x, y, pixels[y * width + x]);
            }
        }
        return out;
    }

    private static void paintCrack(int[] pixels, int width, int height, int x, int y, boolean critical, Random random) {
        if (x < 0 || x >= width || y < 0 || y >= height) {
            return;
        }
        int index = y * width + x;
        int color = pixels[index];
        int a = color >>> 24;
        if (a == 0) {
            return;
        }
        // 破损阶段：少数裂纹点直接挖穿，露出里面的皮肤/内层
        if (critical && random.nextInt(6) == 0) {
            pixels[index] = 0;
            return;
        }
        int r = (int) ((color & 0xFF) * 0.30F);
        int g = (int) (((color >>> 8) & 0xFF) * 0.28F);
        int b = (int) (((color >>> 16) & 0xFF) * 0.26F);
        pixels[index] = (a << 24) | (b << 16) | (g << 8) | r;

        // 顺手描一下下方/右方，让裂纹有粗细
        if ((x + 1) < width) {
            int i2 = index + 1;
            int c2 = pixels[i2];
            if ((c2 >>> 24) != 0) {
                int a2 = c2 >>> 24;
                pixels[i2] = (a2 << 24) | (((int) (((c2 >>> 16) & 0xFF) * 0.45F)) << 16)
                        | (((int) (((c2 >>> 8) & 0xFF) * 0.43F)) << 8) | (int) ((c2 & 0xFF) * 0.45F);
            }
        }
        if ((y + 1) < height) {
            int i3 = index + width;
            int c3 = pixels[i3];
            if ((c3 >>> 24) != 0) {
                int a3 = c3 >>> 24;
                pixels[i3] = (a3 << 24) | (((int) (((c3 >>> 16) & 0xFF) * 0.45F)) << 16)
                        | (((int) (((c3 >>> 8) & 0xFF) * 0.43F)) << 8) | (int) ((c3 & 0xFF) * 0.45F);
            }
        }
    }

    /** 给预览工具用的说明串。 */
    static String describe(float ratio) {
        return String.format(Locale.ROOT, "ratio=%.2f stage=%s", ratio,
                ratio <= CRITICAL_BELOW ? "critical" : (ratio <= WORN_BELOW ? "worn" : "normal"));
    }

    private static boolean prewarmed;

    /**
     * 调试用：把资源包里所有人体护甲贴图的两个损坏阶段一次性生成出来。
     * 启动参数 -Dmikania.hp.prewarm=true 时在进世界后跑一次，
     * 用来确认"读原图 → 生成 → 注册进 TextureManager"这条链是通的（不需要真的打到破甲）。
     */
    public static void prewarm() {
        if (prewarmed) {
            return;
        }
        prewarmed = true;
        Minecraft mc = Minecraft.getInstance();
        if (mc.getResourceManager() == null) {
            return;
        }
        int ok = 0;
        int failed = 0;
        for (Identifier base : mc.getResourceManager()
                .listResources("textures/entity/equipment", id -> id.getPath().startsWith(EQUIPMENT_PREFIX) && id.getPath().endsWith(".png"))
                .keySet()) {
            for (boolean critical : new boolean[]{false, true}) {
                String stage = critical ? "_critical" : "_worn";
                Identifier wanted = Identifier.fromNamespaceAndPath(base.getNamespace(),
                        base.getPath().substring(0, base.getPath().length() - 4) + stage + ".png");
                if (generate(base, wanted, critical) != null) {
                    ok++;
                } else {
                    failed++;
                }
            }
        }
        LOGGER.info("[MikaniaHP] prewarm done: {} textures ok, {} failed", ok, failed);
    }
}
