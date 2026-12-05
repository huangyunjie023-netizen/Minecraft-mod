# Mikania HP Display

Minecraft **26.2** 的客户端 Fabric 模组，做三件事：

- **头顶血量** — 所有生物（怪物、动物、村民、傀儡、玩家）头顶显示 `名字 [血量]`，按血量比例变色
- **命中显示** — 自己射出的弹射物命中后，屏幕左下角显示对手血量，5 秒淡出
- **护甲破损** — 对手穿在身上的护甲按耐久显示裂纹和破洞

纯客户端、只读：不发包、不改任何数据、不影响服务端判定。
不依赖 Fabric API，Sodium / Iris 正常，多人服务器可直接用。

---

## 下载安装

1. 下载 [`mikania_hp-2.2.0.jar`](mikania_hp-2.2.0.jar)
2. 客户端需要 **Minecraft 26.2** + **Fabric Loader ≥ 0.18**
3. 把 jar 放进 `.minecraft/mods/`
4. 启动

不需要 Fabric API，也不需要其它依赖。
Lunar Client 不加载外部 mod，用不了。

---

## 效果

| 功能 | 表现 |
|---|---|
| 头顶血量 | `僵尸 [19.9]`，>66% 绿 / >33% 黄 / 其余红，64 格内 |
| 命中显示 | 左下角一个数字（如 `13.0`），0.75 倍字号贴边，颜色随血量 |
| 护甲破损 | 剩余耐久 ≤40% 出裂纹，≤15% 明显发暗 + 破洞 |

名字牌不做遮挡剔除（原版行为），所以隔着方块也能看到敌方血量。

---

## 实现要点

三个功能各一个 mixin，都不走"逐类打补丁"的路子。

### 1. 头顶血量

26.2 的名字牌链路是：

```
EntityRenderer#extractRenderState
 └─ extractNameTags(...)                    // 3 参，子类可覆盖
     └─ EntityRenderer#extractNameTags(Entity, EntityRenderState, float, double, double)
        // protected final —— 子类改不了，所有实体都从这里过
```

`shouldShowName` 被 `LivingEntityRenderer` / `MobRenderer` / `AvatarRenderer` 各覆盖一次，
还叠着 Team 可见性、customName 等条件，覆盖率极差。所以改为在那个 `final` 方法的
`TAIL` 补一刀：只要 `instanceof LivingEntity` 就写 `state.nameTag`，天然覆盖所有生物。

注意必须同时保证 `state.nameTagAttachment != null`——原版在"不显示"时不清空它，
直接交给 `submitNameTag` 会拿到 null 的 `Vec3`。

### 2. 命中显示

26.2 的 HUD 已经不是"立刻画"，而是 extract 模式：

```
Gui.extractRenderState → Hud.extractRenderState(GuiGraphicsExtractor, DeltaTracker)
                       → 塞进 GuiRenderState
GuiRenderer            → 统一提交
```

`GuiGraphics` 换成了 `GuiGraphicsExtractor`，画法只有 `fill` / `text` / `pose()`。
注入 `Hud#extractRenderState` 的 TAIL，F1 隐藏 HUD 时该方法不调用，面板自动跟着隐藏。

命中判定不解析任何数据包，纯轮询：

1. 遍历 `ClientLevel#entitiesForRendering()`
2. 每帧记录**本机玩家发射的** `Projectile` 位置（800ms 轨迹）
   —— `Projectile#getOwner()` 在客户端可用，原版 `recreateFromPacket` 会用
   `packet.getData()` 还原 owner
3. 生物掉血且附近 6 格内有自己的弹射物轨迹 → 判定命中

避坑：轨迹样本只在**位移 > 0.05 格**时才刷新时间戳，否则插在地上的箭、窝在水里的鱼漂
会被永远当成"刚刚飞过"，附近生物被烧一下就会误报。鱼漂还按类型直接排除。

### 3. 护甲破损

26.2 的护甲贴图是数据驱动的（`assets/minecraft/equipment/*.json`），
渲染侧只剩一处能同时看到贴图 id 和 ItemStack：

```java
tex = customTexture != null ? customTexture
                            : layerTextureLookup.apply(new LayerTextureKey(layerType, layer));
```

`@Redirect` 这个 `Function.apply`（`ordinal = 0`，本方法里第二个 apply 是盔甲纹饰的
sprite 查找，不能动），把 id 换成 `xxx_worn.png` / `xxx_critical.png`。

贴图两条路，**材质包优先**：

1. 材质包里画了 `xxx_worn.png` / `xxx_critical.png` → 直接用
2. 没画 → 运行时拿原贴图算：整体压暗 + 随机游走裂纹（破损阶段再挖洞），
   用 `DynamicTexture` + `TextureManager.register` 注册

第二条的好处是**用的是哪套护甲贴图就基于哪套生成**，材质包换画风时损坏效果自动跟着变。

---

## 目录

```
mikania_hp-2.2.0.jar   编译好的模组
res/
  fabric.mod.json      模组元数据
  mikania_hp.mixins.json
src/com/mikania/hp/
  HitTracker.java              弹射物命中判定 + 左下角数字
  ArmorDamageTextures.java     护甲损坏贴图：换 id / 生成 / 注册
  mixin/EntityRendererMixin.java          头顶血量
  mixin/HudMixin.java                     左下角 HUD
  mixin/EquipmentLayerRendererMixin.java  护甲贴图替换
```

---

## 从源码构建

没有用 Gradle/Loom，直接对着客户端的命名 jar 编译：

```powershell
javac -encoding UTF-8 -d build\classes -cp "<26.2 命名 jar 所在的完整 classpath>" `
      (Get-ChildItem src -Recurse -Filter *.java).FullName
```

然后把 `build\classes` 里的 `.class` 和 `res` 里的两个 json 按原有相对路径打进 jar
（**条目必须用正斜杠**）。

### 踩过的坑

1. **ASM 要 5 个 jar**：`asm`、`asm-tree`、`asm-analysis`、`asm-commons`、`asm-util`
   全部 9.10.1。少一个会在 `MinecraftGameProvider` 初始化时炸
   `NoClassDefFoundError: org/objectweb/asm/tree/ClassNode`。
2. **mixin 配置必须 `"compatibilityLevel": "JAVA_25"`**（26.2 是 class 69）。
   日志里 `JAVA_25 higher than max supported (JAVA_13)` 是 sponge-mixin 的误报。
3. **mixin 类里的静态字段/方法必须是 `private`**。
4. **jar 条目必须用正斜杠**，用 .NET `ZipFile.CreateFromDirectory` 在 Windows 上
   会写成反斜杠，Java 加载不到类。
5. 手动启动时 classpath 会超过 cmd.exe 的 8191 字符上限，要用 `java @args.txt`；
   而 argfile 里 `\` 是转义符，路径必须写正斜杠。

### 调试开关

| 参数 | 作用 |
|---|---|
| `-Dmikania.hp.demo=true` | 左下角常驻一个假目标，检查排版 |
| `-Dmikania.hp.prewarm=true` | 进世界后预生成所有护甲损坏贴图并打日志 |

---

## 已知限制

- 血量来自服务端同步，服务端隐藏血量就显示不了。
- 命中判定靠"掉血 + 附近有我的弹射物"，生物在你箭旁边被火烧死也会被算成你打的。
- 同一时间只显示最后一个命中的目标。
- 护甲破损只影响穿在身上的那层；物品栏图标另一套。
- 仅针对 26.2 编译，26.3 未验证。

---

## 许可

MIT
