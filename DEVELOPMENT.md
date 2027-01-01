# RadSurvival 开发文档

> 面向**维护者与二次开发者**。使用者请看 [README.md](README.md)，只看配置/命令/API 看
> [ADVANCED.md](ADVANCED.md)，设计规格与决策记录看 [plan.md](plan.md)，实机验收证据看
> [ACCEPTANCE.md](ACCEPTANCE.md)。
>
> 最后更新：2026-12-31（v1.7：上端升到 26.4.1、新增 `updater/` 更新器工程；主工程 408 条 + 更新器 41 条）

---

## 0. 上手路径（新维护者从这里开始）

| 顺序 | 做什么 | 耗时 |
|---|---|---|
| 1 | 跑通 `mvn -B clean package`，确认 **408 条全绿**（JDK 21，见 §12 警告）；再跑 `mvn -B -f updater/pom.xml package` 确认更新器 **41 条全绿** | ~5 min |
| 2 | 读 [§3 一轮结算的完整链路](#3-一轮结算的完整链路)，这是全插件的主动脉 | 5 min |
| 3 | 读 [§3.1 露天判定的缓存与列键](#31-露天判定的缓存与列键v13-改写-v132-修下界改判定前必读)，判定抖动的根因都在这里 | 5 min |
| 4 | 读 [§10 已知问题与踩坑](#10-已知问题与踩坑记录)，避开历史真实故障 | 10 min |
| 5 | 读 [§4 伤害出口](#4-伤害出口damageapplier)，改伤害相关代码前必看 | 5 min |
| 6 | 想动手时查 [§13 扩展点速查](#13-扩展点速查按需求找位置) | 随时 |
| 7 | **要改既有逻辑前**，先看 [§10.5 排查方法论](#105-v12-排查方法论怎么把看起来没问题的代码查出洞) | 8 min |
| 8 | 要碰「服务端检测 / 拒绝加载 / 调度」类代码，加读 [§10.8.1 单测全绿 ≠ 代码被走到过](#1081-单测全绿-那段代码被走到过folia-死代码) 与 [PLATFORMS.md](PLATFORMS.md) | 8 min |
| 9 | 要改**抗尘埃药的合成结构**（世界多方块），读 [§10.9](#109-v141-制药台结构简化为竖列三格需求变更类改动的注意点)（改结构要连带同步 5 处文档 + 2 处运行期文案 + 存量建筑迁移指引） | 5 min |

> **最容易被忽略的一条**：本插件的伤害数字**不是**靠 `DamageType` 区分的，
> 而是靠「结算瞬间摘掉盔甲 + 时间窗标记」这套机制。看到相关代码觉得绕，先读 §4.2。

> **第二容易被忽略的**：**测试全绿不代表那段代码被执行过**。v1.4 的 Folia 防御分支
> 有 14 条测试 + 3 项反向验证护航，真机上却一行都没跑（服务端在加载阶段就拒了）。
> 详见 §10.8.1——这类「值对但不可达」的缺陷，只有真机能抓到。

---

## 1. 项目速览

| 项 | 值 |
|---|---|
| 目标平台 | Paper **1.21.11 – 26.4.1**（1.21.11-132、26.3-259、26.4-71、26.4.1-94 均实测），`api-version: '1.21.11'` |
| 语言/JDK | Java **21**（`maven.compiler.release=21`），产物是 21 字节码 |
| 构建 | Maven 3.10+，**JDK 21**（本机验证：`D:\java21`，Azul Zulu 21.0.12.1） |
| 产物 | 自包含 fat jar，约 1.9 MB，内嵌库已 relocate 到 `com.ft.radsurvival.lib.*` |
| 测试规模 | 主工程 **408 条**（纯内核 + MockBukkit 集成）+ 更新器 **41 条**，全绿、无跳过 |
| NMS | **零依赖**（纯 Bukkit/Paper API） |

**一句话架构**：`config` 解析并校验 → `core` 七单例承载全部纯逻辑 → `RadiationTask` 每
`tick-interval` 跑一轮 → `feedback` 负责表现 → `item` 承载抗尘埃药 → `api` 对外收敛读写。

---

## 2. 包结构与职责

```
com.ft.radsurvival
├── RadSurvivalPlugin      插件入口：装配、reload、onDisable（薄壳，不含业务逻辑）
├── command/               命令层
│   ├── SubCommand          子命令枚举（路由表 / 别名 / 权限）
│   ├── RadCommand          /rad 各分支实现（status / dust / reload …）
│   └── CommandOutput       统一排版（fixed / percent / trim）
├── config/
│   ├── PluginConfig       纯 Java 配置模型 + 全量校验（不依赖 Bukkit 服务）
│   └── (内部 record)      ArmorConfig / CorrosionConfig / FeedbackConfig /
│                          CommandsConfig / AntiDustConfig / DustLevel
├── core/                  ★ 判定与结算内核（可纯单元测试）
│   ├── RadiationMath      伤害/累积/倍率/曲线的纯函数（单调有界）
│   ├── DayNightProvider   昼夜阶段与 timeFactor（含线性插值）
│   ├── ArmorCalculator    部位权重 × 材质系数 → 减免率
│   │                      + applyFloor() 最低杀伤保底（v1.2）
│   ├── DustImmunity       ★ 抗尘埃药免疫窗口（注入时钟，v1.2）
│   ├── SunExposureChecker 露天判定（方块列缓存 + 异步补扫 + 粘滞层；v1.3 缓存键不含 y）
│   │                      topmostCoverY / isSkyOpen / blockCountsAsCover 纯内核 + ColumnKey 列键
│   │                      + columnScanStartY 整列起点 + ScanDispatcher 异步缝
│   ├── CorrosionMeter     腐蚀值权威存储（内存）+ PDC 持久化 + 阶段回调
│   ├── DamageApplier      事件广播 + 真实掉血（唯一伤害出口）
│   ├── RadiationTask      主循环：过滤链 → 判定 → 腐蚀步进 → 免疫 → 伤害
│   ├── PlayerRadState     单玩家结算镜像（HUD/调试读口）
│   └── RadiationServices  七单例容器（reload 时整体重建）
├── item/                  ★ 抗尘埃药（v1.2；结构于 v1.4.1 简化为竖列三格）
│   ├── DustItemFactory    物品构建 + PDC 档位标识 + 档位反查
│   ├── DustCraftStructure 多方块结构判定（上铁砧 + 中发射器 + 下铁块）★只读纯函数，无状态
│   └── DustCraftGui       ★ 合成界面与触发（木棍右键铁砧 / 容器使用约束）
├── compat/                ★ 第三方插件兼容（v1.6；全部「检测不到就旁路」）
│   ├── LoginGate          登录宽限门：join 时刻 + API/时间双判据 → 冻结结算
│   ├── AuthBackend        登录后端抽象（Boolean 三态：true/false/无法判定）
│   ├── AuthMeBackend      AuthMe v3 API 反射（★必须用对方插件的类加载器）
│   └── ShopGuard          箱子商店识别（装了商店插件 + 容器挂牌 → 让出容器限制）
├── feedback/              表现层
│   ├── FeedbackService     HUD 双条 / 阶段播报 / 粒子音效 / BossBar（兼作受击监听器）
│   ├── HudRenderer         纯字符串渲染（等级条 / 腐蚀条 / ◆抗尘 标记，可纯单测）
│   ├── HurtFlashEnhancer   红闪抑制抽象（无协议库时的降级实现）
│   └── ProtocolLibHurtFlashEnhancer  红闪抑制（检测到 ProtocolLib 时启用）
├── listener/              5 个常驻监听器（+ 开启抗尘埃药时追加 2 个，共 7 个）：
│   ├── PlayerSessionListener    join/quit/death：状态预填、PDC 落盘、离线清理、清免疫
│   ├── RadiationMarkListener    在事件瞬态 PDC 打 radsurvival:source=radiation 标记
│   ├── SunRadiationListener     ★伤害门控：SunMark 时间窗 + classify 认领太阳伤害
│   │                            + restoreVanillaDefense 补偿外部伤害的原版减免
│   ├── DamageTagListener        死亡文案：时间窗 + GENERIC 无实体双判据
│   └── AntiDustListener         ★服药结算：降腐蚀 + 免疫 + 解毒 + 冷却（v1.2）
├── placeholder/           PlaceholderAPI 扩展（缺失时零加载）
│   ├── PlaceholderBridge      软依赖桥（无 PAPI 时零开销）
│   └── RadSurvivalExpansion   %radsurvival_*% 占位符实现
└── api/                   对外扩展点
    ├── RadiationExposureEvent    每轮辐射结算前后可介入
    ├── CorrosionStageChangeEvent 腐蚀阶段跳变广播
    └── RadSurvivalApi            只读者门面
```

```
updater/                     独立 Maven 工程（artifactId radsurvival-updater，产物 RadSurvivalUpdater.jar）
├── pom.xml                  不并进根聚合：根工程的单模块构建与所有文档命令保持原样
└── src/main/java/com/ft/radsurvival/updater
    ├── UpdaterPlugin        入口：读配置、定时检查、注册 /radupdate（不热加载、不自动重启）
    ├── UpdaterCommand       /radupdate status|check|update
    ├── UpdateService        ★ 全部决策逻辑（无 Bukkit 依赖，可纯单测）
    ├── ReleaseSource        发布来源接口 + Github 实现（ETag 条件请求）
    ├── Release / ReleaseVersion  发布与版本号（日期式与语义化各自比较）
    ├── JarVerifier          ★ 两道防线：SHA-256 + jar 内 plugin.yml 身份；原子替换
    └── UpdaterConfig        扁平 key: value 配置（故意不引 YAML 库）
```

> **为什么更新器单独一个工程**：它是**另一个插件**（`plugin.yml` 名字、生命周期、
> 依赖面都不同），塞进主工程会让「一个 jar 通吃服务端」的产物里混进第二份 `plugin.yml`。
> 根工程仍是单模块，`mvn -B clean package` 的行为不变。

> `DustCraftGui` 虽在 `item/` 包，但它实现了 `Listener` 并注册进 HandlerList，
> 所以那「7 个监听器」= `listener/` 里 4 个 + `FeedbackService` + `item/DustCraftGui` + `AntiDustListener`。

> 注册顺序在 `RadSurvivalPlugin#onEnable`：基础 5 处 `registerEvents`，再经
> `installAntiDust()` 追加 2 个（`DustCraftGui` + `AntiDustListener`），共 7 个。
> **SunRadiationListener 必须用 LOWEST 优先级**——它要先于第三方插件看到原始伤害值。
>
> **抗尘埃药的监听器只在首次装配时注册一次**：`installAntiDust()` 在 reload 路径上复用同一实例
> （两个类都从 `plugin.config()` 动态取配置，因此自动跟随新配置），只清掉旧冷却。
> 不要改成「每次 reload 都 registerEvents」——Bukkit 的 `HandlerList` 不支持按实例注销，
> 重复注册会让同一事件被处理多次。

**分层铁律**

1. `core` 与 `config` **不得**持有 Bukkit 服务引用的重逻辑——保证可脱离服务器单测。
2. 一切**内存态**（腐蚀值、PDC、状态镜像）收敛在 `CorrosionMeter` / `RadSurvivalApi`；
   禁止外部直接碰 `RadiationTask#statesView`。
3. 一切**伤害**只经 `DamageApplier` 出口，便于统一挂反馈与归因。
4. 监听器与命令**动态取** `plugin.services()`，不缓存容器引用（reload 会换实例）。

---

## 3. 一轮结算的完整链路

```
RadiationTask.run()
  └─ 遍历在线玩家
       ├─ ① 世界/维度白名单过滤（不在内 → 恢复分支：停腐蚀步进）
       ├─ ② 昼夜阶段 → timeFactor（夜晚 ×night-multiplier，可线性插值）
       ├─ ③ 露天判定（SunExposureChecker，安全区 → 恢复分支）
       ├─ ④ 盔甲减免（ArmorCalculator，Σ 部位权重 × 材质系数）
       ├─ ⑤ 腐蚀步进（先累后打；值域钳 [0, max]）
       ├─ ⑥ 抗尘埃药免疫窗口（DustImmunity → IMMUNE，跳过 ⑦⑧）
       ├─ ⑦ 伤害合成：max(base × timeFactor × corrosionMult × (1 − armorReduction),
       │                    base × timeFactor × corrosionMult × minDamageFraction)
       └─ ⑧ DamageApplier.apply(...) → RadiationExposureEvent → damage()
```

**三条口径（改动前必读）**

1. **先累后打**：腐蚀步进发生在伤害计算**之前**，本轮累加的腐蚀立刻计入倍率。
2. **无敌帧**：`tick-interval ≥ 20`（`PluginConfig` 校验下限），否则伤害会被原版无敌帧吞掉。
3. **不双重减免**：见 §10.3 —— 由「结算瞬间摘甲」保证，而非依赖伤害类型。

> **v1.2 变化**：⑥ 之前有一级「`armorReduction >= 1.0` → IMMUNE」短路，已删除。
> 现在 `RoundResult.IMMUNE` 的唯一来源是 ⑥ 的抗尘埃药窗口；护甲只能减伤，且被 ⑦ 的保底兜住。
> 免疫判定刻意放在 ⑤ **之后**——先累后打的口径不能因为免疫而松动（腐蚀照常在免疫窗口外累积，
> 窗口内则完全不步进，避免「喝药期间偷偷攒腐蚀」和「喝药反而被腐蚀」两种观感都不对）。

> **免疫的正确实现方式（易错）**：免疫**不是**「算完伤害再提前 return」，而是把免疫翻译成
> 「本轮视作遮蔽」传给结算内核（`settle(id, exposed && !dustImmune, ...)`），让腐蚀步进走
> **恢复分支**。这样「先累后打」的顺序不变，变的只是本轮累积速率取什么值。
> 任何新增的「免疫 / 免伤」类机制都要自问一句：**累积速率归零了吗？**（详见 §10.4）

### 3.1 露天判定的缓存与列键（v1.3 改写 / v1.3.2 修下界，改判定前必读）

`SunExposureChecker` 分三层，改任何一层都要先弄清「缓存的键到底该由哪些轴决定」：

| 层 | 作用 | 关键约束 |
|---|---|---|
| 纯内核 | `topmostCoverY(topYExclusive, startYInclusive, blockCovers)` 自上而下扫，首个阻挡即**顶遮挡**；`isSkyOpen` 是它的等价单点形态 | 无 Bukkit 依赖，可纯单测 |
| 缓存 | 权威层（TTL 60s）+ 粘滞层（无过期、容量封顶） | 值是**顶遮挡高度**而非布尔 |
| 适配 | `isExposed(World, Location)` 用 `BlockData#isOccluding()` + `!Block#isPassable()` 构造谓词 | 主线程守护：非主线程一律按露天保守应答 |

**列键 `ColumnKey(world, sectionX, sectionZ)`——键里刻意不含 y**

露天判定的扫描结果是**整列**的顶遮挡高度，与眼睛所在高度无关：`eyeY > topCover` 对列内任意眼位
都精确成立。因此列内**所有眼高必须共享同一个缓存条目**。旧实现把 `sectionY` 编进键，且扫描起点
取「该段底」，同时引入两个缺陷：

1. **同列结果互相覆盖**：同一列被不同 y 段各扫一次，各自写入「从该段底起算」的顶遮挡。列内该
   区间没有遮挡时，各段算出的哨兵值**互不相同且都偏高** → 同一列上的判定在相邻两次结算之间
   来回切换，表现为「贴墙/进出门时判定时有时无」。
2. **重复整列扫描**：默认眼高 1.62 = 第 4 段、蹲下 1.27 = 第 3 段，**蹲下站起就换键** →
   重新自上而下扫一遍；地面附近上下移动则几乎每轮都在扫。

修复要点：
- 键去掉 y（`ColumnKey.of(world, x, z)`；三参重载保留为 `@Deprecated`，y 被忽略）；
- 扫描起点取 `columnScanStartY(world.getMinHeight())` = `minHeight - 1`，**不能复用眼高所在的段底**——
  否则段底以下、眼位以上的空白会被漏掉，低眼位被误判为遮蔽（**漏判危险**，比误判安全更糟）。
- **扫描下界必须由世界驱动，不能写死常量**（v1.3.2 踩坑）：曾经写死 `0 - 1 = -1`，理由「1.21
  世界 y 从 -64 起，0 已在其上」是错的——1.21 主世界 y 范围 `-64..319`，负 Y 是深板岩层/矿洞/
  竖井/部分出生点的正常可玩区域。停在 -1 等于 `[-64,-1]` 的方块**从未被读过**，无遮挡列返回
  哨兵 `-2`，判据 `-60 > -2` 为假 → 判「遮蔽」→ 白天不掉血。详见 §10.7。

**通用教训**：任何「按段缓存派生量」的缓存都要问一句——**这个派生量与段的哪些轴真正相关？**
本处的派生量（顶遮挡高度）只与 x/z 列相关，y 是**查询参数**而不是**键的一部分**。
（`SunExposureCheckerTest#cacheEntriesAreColumnScoped` 用条目数把这条钉死。）

**三层读取顺序**（`isExposed` 的缓存入口）：
1. 权威命中 → 直接按真实眼位判（列内任意眼高精确）；
2. 权威过期但有粘滞值且 `async-exposure-scan: true` → 当轮返回**上一已知判定**，同时按列去重
   派发一次异步补扫（主线程零方块读取）；
3. 冷启动（从未记录过该列）/ 同步模式 → 主线程直算，首轮精度与同步口径完全一致。

异步任务内异常一律吞掉、不发布、释放在途标记、下轮自然重试——**绝不反噬结算主线**。


---

## 4. 伤害出口（`DamageApplier`）

```java
DamageApplier.apply(player, exposed, damage, armorReduction, corrosion, timeFactor)
```

- 广播 `RadiationExposureEvent`（可取消；取消即不落地伤害，腐蚀数值不回滚）；
- 事件之后经 `DamageExecutor` 注入点执行真实 `damage()`；
- 生产执行器 = `ARMOR_NEUTRALIZING_EXECUTOR`（摘下盔甲 → `damage()` → 还甲）；
- 挂点 `setDamageFeedbackHook(...)` 供 `FeedbackService` 记录掉血归因，**reload 必须解绑**。

### 4.1 伤害通道（`DamageChannel`）

| 通道 | id | 含义 |
|---|---|---|
| `SUN` | `SUN` | 本插件（日晒/辐射）结算的伤害 |
| `EXTERNAL` | `EXTERNAL` | 其他一切来源（第三方 `/damage`、雷击、生物…） |

`RadiationExposureEvent#getDamageChannel()` / `getDamageChannelId()` 对外暴露，
让第三方插件能区分「这是插件打的」还是「只是恰好也是 CUSTOM」。

### 4.2 `CUSTOM` 的归因难题与门控

Bukkit 的 `DamageCause.CUSTOM` **无法反查来源**，而 `/damage <p> 10 minecraft:generic`、
雷击等也会落到 `CUSTOM`。因此不能用类型判断归属。现方案（`SunRadiationListener`）：

1. 调用 `damage()` **之前**打一个 `SunMark{atMillis, amount}`（100ms 窗口）；
2. `EntityDamageEvent` 里用 `classify(cause, victimId, damagerId, amount, mark, now)` 判定，
   **四条同时成立**才认领为太阳伤害：`CUSTOM` + 窗口内 + 金额吻合（`1e-6` 容差）+ 伤害者≠受害者；
3. 认领 → 原样放行（公式已是最终值）；不认领 → `restoreVanillaDefense()` 按原版护甲公式
   把减免补回去，让第三方伤害保持原版手感。

---

## 5. 数据与持久化

### 5.1 内存权威（`CorrosionMeter`）

- `get/set/addValue` 全部钳制到 `[0, max]`，`setValue` 会触发**阶段变化回调**（跨阈值播报）；
- 阶段基线 `firstWarnSeen` 保留，避免重进服务器重复首次警告；
- `addStageListener` / `removeStageListener` 必须**成对使用**（reload 解绑）。

### 5.2 PDC（`player.dat`）

每轮值变化即写，强杀不丢整段会话；`quit` 与 `death` 各再兜一次。

### 5.3 键名

| key | 类型 | 含义 |
|---|---|---|
| `radsurvival:corrosion` | `DOUBLE` | 腐蚀值（随 `player.dat` 落盘，重进/重启不丢） |

伤害来源标记写在**事件瞬时 PDC**（`radsurvival:source=radiation`），不占玩家数据。

### 5.4 PlaceholderAPI

`%radsurvival_exposure%`、`%radsurvival_reduction%`、`%radsurvival_timemul%`、
`%radsurvival_corrosion%`。未安装 PAPI 时 `PlaceholderBridge` 完全不加载扩展类（零报错）；
**reload 会先卸旧再注册**（见 §10.3 ④）。

---

## 6. 命令层开发约定

所有子命令声明集中在 `SubCommand` 枚举（名称/别名/用法/权限/摘要），新增子命令只需：

1. 在 `SubCommand` 加枚举值；
2. 在 `RadCommand.onCommand` 的 `switch` 加分支；
3. 在 `onTabComplete` 的 `switch` 加补全规则。

**输出约定**（`CommandOutput`）：

- `header(...)` 标题行、`section(...)` 分组、`kv(键, 值)` 对齐键值、`verdict(徽标, 文本)` 结论；
- **对齐按显示宽度计算**：CJK 与 `▲△▓░◆✔✖■□` 在 Minecraft 默认字体占 2 列，其余 1 列。
  新增这类符号时**务必加进 `WIDE_SYMBOLS`**，否则整段错位；
- 数字：`fmt()` 去尾零（`1.0`→`1`）、`fixed(v, n)` 固定小数、腐蚀读数固定两位（与 PDC 精度一致）。

> 测试会断言若干文案锚点（如「控制台摘要」「内存权威」「预计本轮结算」「corrosion：」）。
> 改排版时请保留这些定位串，或同步更新 `RadCommandMockBukkitTest`。

---

## 7. 日志约定

| 级别 | 用途 |
|---|---|
| `INFO` | 仅启动 3 行摘要 + reload 结果 + 可选增强接入（ProtocolLib/PAPI） |
| `WARNING` | 可降级异常（反馈层隔离、单玩家结算异常、配置 reload 失败） |
| `SEVERE` | 配置非法拒绝启动 |

**降噪原则**：装配期的「降级说明」（如 WIHN→WHITE_SMOKE）不刷屏，细节挂
`-Dradsurvival.verbose=true`。启动摘要与 `/rad status` 控制台摘要**同源**
（`RadiationServices#describeFlags`），避免两处口径漂移——改配置项时只需改这一处。

> **Windows 控制台乱码**：插件输出 UTF-8，Windows 控制台是 GBK，日志里中文会花屏；
> 经 RCON/玩家聊天完全正常，**不是插件缺陷**。启动加 `-Dstdout.encoding=UTF-8` 或先
> `chcp 65001` 即可。

---

## 8. 测试

### 8.1 结构与运行

```
src/test/java/com/ft/radsurvival/
├── config/    PluginConfigValidation 等（纯 Java，无需服务器）
├── core/      RadiationMath / DayNight / Armor / Corrosion / SunExposure / DustImmunity / MinecraftVersion（纯内核）
├── feedback/  HudRenderer 纯函数
├── listener/  SunRadiationListenerTest（伤害通道归因纯内核）
├── compat/    LoginGate / AuthMeBackend（隔离类加载器）/ ShopGuard —— v1.6 插件兼容
├── placeholder/ RadSurvivalExpansionTest（PAPI 是 provided，天然在测试类路径上）
└── mockbukkit/ 集成测试（MockBukkit 4.116.3，包 org.mockbukkit.mockbukkit）
```

```powershell
$env:JAVA_HOME='D:\java21'
$env:MAVEN_OPTS='-Duser.language=en -Dfile.encoding=UTF-8'   # 避免 GBK 下中文编译错误
mvn -B clean package            # 全量（408 条）
mvn -B test -Dtest=RadCommandMockBukkitTest   # 单类

# v1.7 起：前向兼容编译守卫（用 26.4.1 的 API 再编一遍，只编译、不发布）
$env:JAVA_HOME='D:\java25'
mvn -B -Platest-api -DskipTests compile
```

> **两条编译路径都必须绿**：基线编译保证「在老服上不缺方法」，前向编译保证
> 「在新服上没被删接口」。只跑其中一条会漏掉一半的版本漂移。

### 8.2 MockBukkit 的已知限制与应对

- `BlockData#isOccluding` **未实现** → 露天判定通过 `RadiationTask.ExposureResolver` 注入假实现；
  伤害通过 `DamageApplier.DamageExecutor` 注入。
  **除这两个观测点外，过滤链/腐蚀步进/免疫短路/事件/伤害全部走生产代码。**
- `damage(double, DamageSource)` **未实现** → 真实摘甲执行器在测试里会抛
  `UnimplementedOperationException`，因此「摘甲/还甲」用异常路径专门验证（见
  `DamageChannelAndReloadMockBukkitTest#armorRestoredEvenWhenDamageThrows`）。
- `RadSurvivalPlugin` **不能加 `final`**：MockBukkit 用 byte-buddy 子类化插件实例做装载钩子，
  `final` 会被拒（"Cannot subclass ... final types"）。
- TabComplete 直接构造 `new RadCommand(plugin)` 断言，不依赖 mock 的 TabCompleter 存取。
- **`org.bukkit.Tag` 在纯 JUnit 下不可用**：其静态初始化要 Bukkit 注册表，无服务器时抛
  `ExceptionInInitializerError`。任何走 `Tag.ANVIL` / `Tag.LOGS` 的判定（如
  `DustCraftStructure.isAnvil`）**必须放 `mockbukkit/`**，不能按「纯函数」归类。
  这是把 `DustCraftStructureTest` 从 `item/` 挪到 `mockbukkit/DustCraftStructureMockBukkitTest` 的原因。
- **方块容器必须走实时 `BlockInventoryHolder`**：`block.getState()` 返回的是**快照**，
  对它 `getInventory().setItem(...)` 后再 `update()` 在 MockBukkit 里不可靠，
  且生产代码「读中心格 → 写回剩余数量」需要作用于同一份实时容器。
  统一用 `DustCraftStructure.inventoryOf(block)`（内部优先 `BlockInventoryHolder`）。
  测试里也走同一个方法，这样测试与生产是同一路径。
- `ItemMeta#displayName()` 的纯文本序列化在 MockBukkit 里会带方括号包裹，
  断言用 `contains("名称")` 而非 `isEqualTo`。
- `Consumable` 的组件读取方法是 `consumeEffects()`（不是 `effects()`），可用 `javap` 复核：
  `javap -cp target/api-check io.papermc.paper.datacomponent.item.Consumable`。

### 8.3 新增测试的约定

- 纯逻辑优先放 `core/`（快、无依赖）；
- 只要碰 Bukkit 事件/PDC/命令，就放 `mockbukkit/` 并用 `Support.install(...)` 统一装配；
- 「回归钉子」请在注释里写清**钉的是什么 bug**（本仓库历史修复均有此标注）；
- **回归钉子必须做一次反向验证**：把修复改回去，确认测试变红，再改回来。不做这一步的回归测试
  有一半是装饰品（§10.5 ①，v1.3 与 v1.3.2 的钉子均按此流程验证）。
- **取值分布也要覆盖**：写判定类测试时，除了「正常输入」，必须挑**取值范围的两端**各来一条
  （坐标的最低/最高、配置的最小/最大、时间的边界）。v1.3.2 的负 Y 漏判就是因为在 18 条眼高
  用例里**全部 ≥ 64**、没有一条落在负 Y，才在 310 条全绿下漏网。
- **写死常量的断言要慎用**：断言「扫描了 N 格」「执行了 M 次」这类实现细节时，让它从被测
  常量**派生**（如 `MAX_HEIGHT - columnScanStartY(MIN_HEIGHT)`），不要把某个具体字面量
  固化成期望值——否则下界一改，测试反而变成「错误行为的看门人」（v1.3.2 就修过 4 处）。
- **★ 分清「值的错误」与「可达性的错误」**（v1.4 新增，代价是一次差点发布死代码）：
  回归测试天然只验证**函数返回值对不对**，验证不了**这段代码在生产上会不会被走到**。
  v1.4 的 Folia 防御分支就是这样：11 条识别单测 + 3 条接线集成测试 + 3 项反向验证全绿，
  但 Folia 在插件加载阶段就把插件拒了，`onEnable` 根本没执行——**逻辑正确、代码不可达**。
  详见 §10.8.1。

  因此写测试时请自问那一层：
  | 问题 | 谁来回答 |
  |---|---|
  | 这个函数算得对吗？ | 单元测试（`core/`） |
  | 这段代码在生产路径上被调到了吗？ | 集成测试（`mockbukkit/`）——**但仅限 Paper 语义** |
  | 换一个运行环境（别的服务端/加载器/线程模型）还可达吗？ | **只能真机**，见下条 |

- **防御性代码必须真机验证**：凡「检测到不支持 → 拒绝/降级」的逻辑，都是在断言**运行环境**，
  而某些环境行为发生在你的代码存在之前（服务端加载阶段拦截、调度器拒绝、类加载隔离）。
  MockBukkit 跑在 Paper 语义上，天然测不到这些。这类改动请按
  `test-servers/run-smoke.ps1` 在真实分支上各跑一次（v1.4 的流程，结论记 ACCEPTANCE §M）。
- **不可达的代码要能被「发现」**：如果一个分支做了反向验证、也在文档里声称「经测试」，
  但实际永不执行，那它比没有更糟——后来者会相信它。因此文档里描述防御分支时，
  请写明验证**达到哪一层**（单测/集成/真机），不要一律写「已验证」。

### 8.4 测试分布（v1.7，主工程共 408 条）

按包实测（`mvn -B clean package` 的 Surefire 汇总；**须在 JDK 21 下跑**，见 §12）：

| 包 | 条数 | 内容 | 特点 |
|---|---|---|---|
| `mockbukkit/` | 148 | `RadiationTask` / 命令层 / 事件链 / reload / 会话生命周期 / 抗尘埃药全链路 / 登录门结算 / 商店接线 / `Support` / 品牌接线 | 生产代码路径，除注入缝外不 mock |
| `core/` | 137 | `RadiationMath`（纯函数）、`DayNightProvider`、`ArmorCalculator`、`CorrosionMeter`、`SunExposureChecker`（**含 v1.3 列键 + v1.3.2 负 Y 回归**）、`DustImmunity`、`ServerBrand`（含隔离类加载验证）、`MinecraftVersion`（v1.6 版本比较 + **v1.7 的 26.4/26.4.1 两端**）、`SurvivalBudgetRegressionTest` | 最快、最该优先扩充 |
| `config/` | 60 | `PluginConfigValidationTest`、`PluginConfigFeedbackValidationTest` | 纯 Java，无需服务器；**新增配置键必须在这里加校验断言** |
| `command/` | 13 | `CommandOutputWidthTest`（显示宽度/对齐） | 命令包此前零测试，v1.3.1 补齐 |
| `compat/` | 22 | `LoginGate`（双判据/上限/生命周期）、`AuthMeBackend`（**隔离类加载器正反断言**）、`ShopGuard`（挂牌识别） | v1.6；「检测不到就旁路」的旁路路径也要测 |
| `placeholder/` | 9 | `RadSurvivalExpansion`（标识符/各占位符/未知参数/null params） | v1.6；PAPI 是 provided，天然在测试类路径 |
| `feedback/` | 11 | `HudRendererTest`（纯字符串渲染） | 新宽字符要进 `WIDE_SYMBOLS` |
| `listener/` | 8 | `SunRadiationListenerTest`（伤害通道归因纯内核） | `classify` 四条件 |

**更新器（独立工程 `updater/`，共 41 条）**：

| 类 | 条数 | 内容 |
|---|---|---|
| `UpdateServiceTest` | 17 | 决策逻辑全分支（含 FakeSource）：首装/升级/不降级/校验和不符/插件名不符/内容版本错位/草稿/无资产/304/网络失败/仅检查模式/幂等/**304 且缺 jar 时丢 ETag 重问** |
| `JarVerifierTest` | 9 | SHA-256 格式与已知向量、`sha256sum` 三种写法、身份读取（`plugin.yml`/`paper-plugin.yml`/非插件/坏 zip）、安装与 `.bak` |
| `UpdaterConfigTest` | 8 | 默认值、引号与行内注释、未知键、类型错误、负间隔、**目录穿越拦截**、模板自洽（模板必须能解析回默认值且零告警） |
| `ReleaseVersionTest` | 7 | `10 > 3`、跨天/跨月/跨年、两种编号规则不互比、无法解析返回 null |

> 更新器的测试不依赖 Bukkit、不联网：`ReleaseSource` 是接口，测试用 `FakeSource` 穷举分支。
> 这样「校验和不符时是否真的不动现有 jar」这种最关键的问题，才能在没有服务器的情况下被证明。

> **判定类测试的两类盲区**（各被一个真实缺陷验证过）：
>
> 1. **眼高维度**：`SunExposureCheckerTest` 之外，所有集成测试都用**固定眼高**。
>    v1.3 的两个缺陷正是这样在 265 条全绿的套件里活了一整个版本。
>    新增判定相关测试时，务必覆盖「同一位置、眼高变化」这一维度。
> 2. **取值分布**：`SunExposureCheckerTest` 的 18 条用例眼高**全部 ≥ 64**，没有一条落在负 Y，
>    于是 v1.3.2 的负 Y 漏判在 310 条全绿下漏网。新增判定类测试时先问一句
>    **「取值范围的另一端测了吗」**——本例只需把一条用例的眼高从 64 改成 -60，就能提前一个版本发现。

---

## 9. 构建与发布

```powershell
$env:JAVA_HOME='D:\java21'
mvn -B clean package                # 默认：fat jar（生产用）
mvn -B clean package -Plibraries-channel   # thin jar + plugin.yml libraries:（需服务器能连镜像）
```

**发布检查单**

> v1.3 起：第 1~4 项已由 CI 的「Verify tests actually ran」与「Verify fat jar self-containment」
> 两步**自动执行**（push/PR 都会跑）；本清单保留给本地发版前的人工复核。

1. `mvn -B clean package` → `Tests run: 333, Failures: 0, Errors: 0, Skipped: 0`
2. 产物大小约 1.9 MB；jar 内 `com/ft/radsurvival/lib/*` ≥ 1259 项；
   `org/spongepowered/*`、`com/github/benmanes/*` **零泄漏**；
3. 内嵌 `config.yml` 与 `src/main/resources/config.yml` **逐字节一致**；
4. `plugin.yml` 无 `libraries:` 块（fat jar 口径），且 `version` == 发布构建号；
5. 同步 `target/` → `dist/` → `test-server/plugins/`，三处 SHA-256 一致；
6. 实机冒烟：删 `.paper-remapped` 缓存 → 启服 → 确认 `Enabling` 且**无异常栈**。

---

## 10. 已知问题与踩坑记录

| 问题 | 结论 |
|---|---|
| `libraries:` 运行期下载 | 本环境 Central 镜像被重置 → `Error resolving libraries` 拒载；**默认改 shade+relocate**，thin 通道保留 |
| WIHN 粒子 | 1.21.11 无该枚举 → 降级 `WHITE_SMOKE` |
| `damage(double, DamageCause)` | 1.21.11 已移除 → 改用 `DamageSource` + `DamageType.GENERIC` |
| MockBukkit 坐标 | `com.github.seeseemelk` 旧包钉死 1.21.1 会崩 → 用 `org.mockbukkit.mockbukkit:mockbukkit-v1.21:4.116.3` |
| 段缓存布尔误判 | 旧实现缓存"是否露天"→ 同段不同眼位互相污染；现缓存**顶遮挡高度**，任意 eyeY 精确派生 |
| **段缓存 y 键冗余（v1.3）** | 缓存键含 `sectionY` + 扫描起点取段底 → 跨段界重扫 + 段间结果互相覆盖（判定抖动 / 无方块处掉血）。已改为按方块列缓存、整列扫描，见 §10.4 |
| HUD 陈旧镜像 | 旧实现读结算镜像，被过滤轮次不刷新 → 改读 `previewRound` 实时快照 |
| 腐蚀只在 quit 落盘 | 强杀丢整段会话 → 改为**每轮值变化即写** PDC |
| **原版护甲二次减免（v1.1 修复）** | GENERIC **走**护甲减免（旧验收用裸僵尸测出的"不吃甲"是空甲巧合）→ 双重减免 + 安全区伤害被吞成 0。改为结算瞬间摘甲/还甲 + 太阳伤害门控，详见 10.3 |
| **reload 泄漏与占位符（v1.1 修复）** | 旧 `FeedbackService` 的容器阶段回调与 `DamageApplier` 挂点未解绑；`PlaceholderBridge` 从不重注册 → 见 10.3 |
| **`PlayerLoginEvent` 的能力代价** | 任何插件监听它都会让 Paper 打印 `[HorriblePlayerLoginEventHack]` 并使 re-configuration API 失效 → **本项目刻意不监听**；异步登录阶段触达玩家状态会触发线程断言 |
| **`getState()` 是快照（v1.2 踩坑）** | 对 `block.getState()` 的容器 `setItem` 后 `update()` 不保证生效，且「读中心格→写回剩余」会互相覆盖。容器读写统一走 `BlockInventoryHolder#getInventory()`（`DustCraftStructure.inventoryOf`） |
| **`org.bukkit.Tag` 需注册表（v1.2 踩坑）** | 纯 JUnit 下 `Tag.ANVIL` 静态初始化直接 `ExceptionInInitializerError`。用 Tag 的判定只能放 `mockbukkit/` 测 |
| **露天缓存键含 y 段 → 判定抖动 + 重复整列扫描（v1.3 修复）** | 顶遮挡是**整列**属性，与眼高无关。旧 `ColumnKey` 把 `sectionY` 编进键：① 玩家上下移动跨过 16 格段界（默认眼高 1.62=第4段、蹲下 1.27=第3段）即换键 → 每轮重新自上而下扫整列；② 同一列被不同 y 段各扫一次，各自写入「**从该段底起算**的顶遮挡」，无遮挡段算出互不相同的偏高哨兵 → 同一列上判定来回切换，玩家体感「明明头顶没方块却掉血 / 一下安全一下不安全」。修复：键改为 `ColumnKey(world, sectionX, sectionZ)`，扫描统一从 `columnScanStartY()`（= 0−1，低于任何可放置方块）起算整列。**任何「按段缓存派生量」的缓存都要问一句：这个派生量与段的哪些轴真正相关？** 详见 §10.6 |
| **`CommandOutput.percent` 收的是比例** | 传 `0.72` 输出 `72%`；早期误乘 100 导致 `/rad status` 印出 `7200%`（测试抓到） |
| **原版 `USE_COOLDOWN` 不能写在自定义药水上** | 它的冷却分组是原版共享的，写进去会和原版食物/药水互相卡冷却。冷却靠取消 `PlayerItemConsumeEvent`（取消不掉物品）自管 |
| **构建混淆（ProGuard）** | **不可行，已放弃**，详见下节 |
| **插件类加载器互不可见（v1.6 踩坑）** | 读别的插件的类**不能**用 `Class.forName`（只查自己的加载器，永远 `ClassNotFoundException`）。必须拿对方 `Plugin` 实例的 `getClass().getClassLoader()`。回归测试 `AuthMeBackendTest` 用隔离 `URLClassLoader` 同时钉住「对方能找到 / 自己找不到」 |
| **`api-version` 只是下限（v1.6）** | 它无法表达上限；26.4.1 之上只能告警不能拒绝。服务端在加载前比较，低于下限时插件代码一行都跑不到 |
| **26.x 的服务端类文件是 v69（v1.6）** | `-Platest-api` 前向编译必须用 JDK 25，且只能当**编译期守卫**；发布产物永远按 1.21.11 基线 + `--release 21` 编译 |
| **MockBukkit 构造不出 `InventoryClickEvent`（v1.6 踩坑）** | `SimpleInventoryView#convertSlot` 未实现，抛 `UnimplementedOperationException`（表现为测试被 skip）。测「点击是否被拦」只能把判定抽成可调用的只读方法（如 `DustCraftGui#restrictsContainer`），事件回调与测试共用同一行判断 |
| **PowerShell 5.1 + 无 BOM 的 UTF-8 脚本** | 含中文的 `.ps1` 若存成无 BOM UTF-8，5.1 按 ANSI 读 → 一堆 `Unexpected token`。`run-smoke.ps1` 等脚本必须带 BOM |

### 10.1 为什么不做混淆（重要，勿重复尝试）

按需求评估过 ProGuard 7.6.1（rename-only 档），四个死结：

1. **`-dontpreverify` 绝不能用**：Java 21（class 65）加载期强制校验 StackMapTable，
   缺帧直接 `VerifyError: Expecting a stackmap frame at branch target 42` → 插件拒载。
2. 内嵌 Caffeine 的私有 `BoundedLocalCache$*Limiter`（两个同级类共享 `Function` 接口，
   **无共同父类**）会触发 ProGuard 预校验的 `IncompleteClassHierarchyException`。
3. 为绕开 ②，必须把 `lib/*` 排除出混淆输入；此时输入**必须取自 shade 后的类**
   （已 relocate）。若误用 `target/classes`，回灌后引用的是未重定位的
   `com.github.benmanes.*` → 运行期 `NoClassDefFoundError`（已实测）。
4. 即使全部打通，`shade` 在 `package` 末尾替换主产物，与 ProGuard/antrun 的**阶段顺序存在竞态**，
   反复出现"回灌到未混淆 jar"。

排除上述死结后，实际被改名的只有几个内部辅助类（`CommandOutput`→`a` 之类），
**收益远低于维护与事故成本**。若确有需求，请用成熟商业混淆器对**独立 jar** 离线处理，
并完整走一遍第 9 节检查单 + 实机验收。

### 10.2 CI/CD 工作流（`.github/workflows/build-release.yml`）

推送到 `main` / 手动触发 → 构建 + 全量测试 + fat jar 自检 + 发布 Release；PR 跑同样的检查但不发布。
v1.3 起做了一轮优化（序号统计防呆、门禁加强、发布幂等、检查单自动化），要点见下表末四行。

**产物命名**：`RadSurvival-<yyyy>-<MM>-<dd>-<当天第几次构建>.jar`，如 `RadSurvival-2026-10-25-3.jar`。

| 决策 | 原因 |
|---|---|
| 序号 = 当天**已成功完成**的构建数 + 1 | 用「已触发」会在并发排队时让两个 run 抢到同一个号 |
| 日期按 Asia/Shanghai 分桶 | Runner 是 UTC，直接 `date` 会跨日错位 |
| 用 `jq` 的 `fromdateiso8601 \| . + 28800 \| strftime(...)` 而非 `date -d` | `date -d` 在各种实现下行为不一致（Git Bash 的 `date -u` 实测不换算时区），jq 是确定性的 |
| `-Drevision=<yyyy-MM-dd-N>` 注入 `plugin.yml` | 让游戏内 `/version` 与下载文件名一致；本地不传该参数则仍是 `1.0.0-SNAPSHOT` |
| `concurrency.cancel-in-progress: false` | 中途取消会让序号出现空洞 |
| **门禁（v1.3 加强）**：测试总数 ≥ 200 且 Failures/Errors/Skipped 全 0（awk 直接从 surefire 求和，不依赖 bc） | 原「≥100」对「丢了一半测试/被跳过」不设防；「全绿无跳过」是文档口径，就该钉在 CI 上 |
| **fat jar 自检五项（v1.3）**：relocated 条目 ≥1200、原始包零泄漏、`plugin.yml` 无 `libraries:`、`version`==构建号、内嵌 `config.yml` 逐字节一致 | 把 §9 人工检查单第 2~4 项自动化——人肉检查会漏，CI 不会 |
| **发布幂等（v1.3）**：同名 tag 已存在时 `gh release edit` + `upload --clobber` 原位更新 | 产物名即 tag，同日重跑（或序号回退）不该炸；「重跑一次 = 最新产物」 |
| **Release notes 走 `--notes-file`，heredoc 内容与脚本同缩进**（v1.3） | markdown 行首 ≥4 空格会渲染成代码块、表格失效；`run:` 块内缩进会被 YAML 原样保留，必须顶格 |
| `timeout-minutes: 25`（v1.3） | 远端仓库偶发 socket 挂起（§2.2 同源问题），挂死的 run 会堵死并发队列 |

**踩过的坑**

| 坑 | 教训 |
|---|---|
| `.gitignore` 写了未锚定的 `config/` | 连带忽略 `src/main/java/.../config/` 源码包 → CI 报 `package does not exist`。**排除目录必须锚定根目录**（`/config/`） |
| Windows 上 git 默认 CRLF | Actions 的 `run:` 块遇 `\r` 报 `unexpected character` → 必须用 `.gitattributes` 钉 `eol=lf` |
| 本地 `mvn` 绿 ≠ CI 绿 | 本地有 `.m2` 缓存与未入库文件，**必须真跑一次 CI** 才算验证 |

> **排查 CI 的常用命令**
> ```powershell
> gh run list --limit 5
> gh run view <id> --log-failed            # 只打失败步骤
> gh run watch <id> --exit-status          # 阻塞等待并取退出码
> ```
> 注意：PowerShell 里给 `gh --jq` 传含空格/引号的表达式容易被拆参，
> 稳妥写法是 `gh ... --json x | ConvertFrom-Json` 再用管道处理。

### 10.3 v1.1 判定链路加固（四处真实缺陷）

> 起因：一次「排查代码确定功能真实可用」的复核。全部结论均以**真实 1.21.11 客户端 + Paper 132**
> 实测为准，不靠推理。回归测试见 `SunRadiationListenerTest`、`DamageChannelAndReloadMockBukkitTest`。

**① 原版护甲二次减免 / 安全区伤害被吞（最严重）**

- 旧 `DamageApplier` 直接用 `player.damage(amount)` 结算，而这会**再走一遍原版护甲减免**；
  同时 `RadiationTask` 在 `armorReduction >= 1.0` 时**直接跳过 `damage()`**。
  两者叠加的后果不是"少扣一点"，而是**安全区内的第三方伤害全部归零**：
  实测「全套下界合金玩家被 `/damage … 10 minecraft:generic` / 被雷劈」＝ 掉 0 血。
- 旧验收 §C.1 之所以判定"GENERIC 不吃甲"，是因为它用 `/summon zombie` 做靶——
  **僵尸的盔甲槽本来就是空的**，往物品栏塞胸甲不等于穿在 `armor.chest` 上。
- 现方案（`DamageApplier.ARMOR_NEUTRALIZING_EXECUTOR`）：在 `damage()` 的**同步栈内**
  把四件盔甲从装备槽取出、调用后原样放回。护甲点数归零 → 原版防御恒 0，公式成为唯一减免路径。
  摘下的是**同一 `ItemStack` 实例**（实测岩浆浸泡后胸甲仍在且耐久递增），不是复制体。
  关停兜底 `restoreSuspendedArmorAll()` 幂等，防 crash 留空槽。
- **不要**改成"监听 `EntityDamageEvent` 再折算回去"：那会在事件里做一次不可逆的数值改写，
  与第三方插件的减免监听叠加顺序不可控。摘甲是唯一能保证"原版防御恰好为 0"的手段。

**② 外部伤害与太阳伤害共用 `CUSTOM`，无法区分**

- Bukkit 的 `DamageCause.CUSTOM` 无法反查来源，而 `/damage` 与雷击也会落到 CUSTOM。
- 现方案：`SunRadiationListener` 在调用 `damage()` 前打一个 100ms 的 `SunMark`
  （`时间戳 + 金额`），`classify()` 要求 **CUSTOM + 窗口内 + 金额吻合 + 伤害者≠受害者** 四条同时成立，
  才认领为太阳伤害；否则视为外部伤害，交由 `restoreVanillaDefense()` **按原版公式把减免补回去**
  （直接作用于事件数值，而非改写 `armor-damage-reduction` 属性——1.21.11 的 Bukkit API
  没有该常量，`Attribute` 里只有 `ARMOR` / `ARMOR_TOUGHNESS`）。
- `RadiationExposureEvent#getDamageChannel()` 对外暴露 `SUN` / `EXTERNAL`，第三方插件可据此区分。

**③ reload 泄漏：旧反馈实例仍收回调**

- 旧 `FeedbackService.shutdown()` 只停了 HUD 任务，没有解绑 `CorrosionMeter` 的阶段回调
  和 `DamageApplier` 的受击挂点 → reload 后旧实例继续被调用（日志重影、内存泄漏、双重播报）。
- 现方案：构造函数里把回调保存成 `hookRef` / `stageRef` 再注册，`shutdown()` 用**同一个方法引用**
  反注册（`CorrosionMeter.removeStageListener` / `setDamageFeedbackHook(null)`）；
  新增 `CorrosionMeter.forgetAll(Collection<UUID>)` 清理离线残留。

**④ 占位符 reload 后不刷新**

- 旧 `PlaceholderBridge` 的 `registerIfAvailable` 直接 `new` 并注册，**从不 unregister**
  → reload 后 PAPI 仍指向旧插件实例与旧版本号。
- 现方案：静态 `volatile RadSurvivalExpansion registered`，注册前先卸旧的；
  reload 末尾调 `PlaceholderBridge.registerIfAvailable(this)`，`onDisable` 调 `unregister()`。

**踩坑提醒（本轮实际踩到，勿重复）**

| 坑 | 事实 |
|---|---|
| `DamageApplier` 静态字段顺序 | `ARMOR_NEUTRALIZING_EXECUTOR` 的 lambda 引用 `armorSnapshot`，该字段**必须声明在 lambda 之前**，否则 `illegal forward reference` |
| `Player.getAttributeValue(...)` | Bukkit 无此方法；正确写法是 `player.getAttribute(Attribute.ARMOR).getValue()`（注意 `AttributeInstance` 可能为 null） |
| `Attribute.ARMOR_DAMAGE_REDUCTION` | **1.21.11 不存在**（javap 确认），别照着高版本 wiki 写 |
| `PlayerLoginEvent` | 监听它会让 Paper 打印 `[HorriblePlayerLoginEventHack]` 并**禁用 re-configuration API**；本项目不需要它，**不要加回来** |
| 验收环境的回血干扰 | `difficulty peaceful` 或饱食度满时自然回血 ≈1HP/0.7s，血量读数会把伤害盖掉；测血量差必须切 `difficulty hard` 或先在 <1s 内完成读数 |
| `gamerule` 名称 | 实测该环境只认下划线形式（`keep_inventory` ✓，`keepInventory` ✗），别只照着 wiki 写 camelCase |

### 10.4 v1.2 抗尘埃药（结构 + 物品 + 免疫，本轮踩坑）

需求是「发射器上放铁砧，用木棍右键铁砧当合成工具，发射器 UI 作为合成页」。
以下是实现时**实际踩到**的坑，改这块之前先读一遍。

| 坑 | 事实与结论 |
|---|---|
| **这不是配方，是多方块结构** | 用户明确否掉了「数据包 JSON 配方」和「工作台」。`DustCraftStructure` 判的是**世界里真实方块**。当前口径（本版起）：竖列三格 = 最上铁砧 + 核心（发射器/投掷器）+ 最下铁块；v1.2 的「同层 8 邻原木」已被用户要求移除，`RING_FACES` 随之删除。别改回 `RecipeChoice` 思路 |
| **「9 格外围一圈中间农作物」指的是容器 UI，不是世界方块** | 世界结构从来没有「格子」概念；GUI 里那 9 格是发射器自己的 `Inventory`，外围 8 格**只出不进**（放入被取消，取出放行），中心索引 `4` 才是作物位。别写成「只读」——「只读」会让人以为放进去还能拿回来 |
| **`block.getState()` 返回快照** | 对它 `getInventory().setItem(...)` 再 `update()` 在本环境下不可靠；且「读中心格 → 写回剩余数量」若分两次拿快照会互相覆盖。统一用 `BlockInventoryHolder#getInventory()`（封装成 `DustCraftStructure.inventoryOf`） |
| **`Tag.ANVIL` / `Tag.LOGS` 需要 Bukkit 注册表** | 纯 JUnit 下静态初始化直接抛 `ExceptionInInitializerError`。用 Tag 的判定只能放进 `mockbukkit/` 测（`DustCraftStructureMockBukkitTest`） |
| **`org.bukkit.Tag` 的常量名** | 是 `Tag.LOGS`，不是 `Tag.ITEMS_LOGS`（后者不存在）。`Material` 是普通 enum 且实现 `Keyed`，但**不是** `ItemType`，需要时用 `material.asItemType()` |
| **不能给自定义物品注册新 ID** | Bukkit/数据包都不允许插件造新物品。抗尘埃药 = `HONEY_BOTTLE` 基底 + PDC 档位标识（`radsurvival:dust_level`）+ 组件覆盖外观与行为 |
| **`USE_COOLDOWN` 不要写** | 它的冷却分组是原版共享的，写进去会与原版食物/药水互相卡冷却。插件的 20s 冷却靠**取消 `PlayerItemConsumeEvent`** 实现——按 Bukkit 契约取消该事件时**物品不会被移出背包**（见 ADR-7），于是「冷却中喝不掉且不亏东西」自然成立 |
| **`CONSUMABLE` 要写、但 `consumeEffects` 留空** | 写它是为了拿到原版饮用动作（动画/音效/扣物品）；效果列表必须空，否则绕过冷却与降腐蚀逻辑 |
| **`Consumable` 的读口是 `consumeEffects()`** | 不是 `effects()`。API 事实用 `javap -cp target/api-check io.papermc.paper.datacomponent.item.Consumable` 复核，别靠记忆 |
| **`PotionEffectTypeWrapper.values0()` 不存在** | 枚举效果统一用 `PotionEffectType.getByName(String)` 拿 |
| **免疫期间必须「不累积」，不只是「不受伤」** | 这一条**曾经写错过**：免疫判定放在腐蚀步进之后、只做提前 `return`，结果腐蚀照常上涨并落盘，而 HUD 却显示 `◆抗尘`——玩家看得见腐蚀条还在动，与「免疫」二字直接矛盾。正确做法是把免疫翻译成「本轮视作遮蔽」传给结算内核（`settle(id, exposed && !dustImmune, ...)`），让 `step()` 走**恢复分支**。这样「先累后打」的顺序不变，变的只是本轮累积速率取什么值。**任何新增的「免疫/免伤」类机制都要问一句：累积速率归零了吗？** |
| **免疫是内存态，quit / death 都要清** | `DustImmunity` 不落盘。`AntiDustListener#onQuit` 清冷却，`PlayerSessionListener#onDeath` 清免疫——两处都要，否则「下线喝药上线免伤」「喝药自杀复活免伤」都能白嫖。死亡清理原先漏了，是 v1.2 排查时补的 |
| **抗尘埃药的监听器只注册一次，但 reload 要换绑 factory** | 两个监听器 reload 时复用实例（都从 `plugin.config()` 动态取配置）。但 `DustCraftGui` 构造时注入的 `DustItemFactory` 内含**旧 `PluginConfig`**，reload 后若不换绑就是「判定用新配置、产出用旧配置」。现由 `installAntiDust` 调 `rebind(factory)` 处理，字段是 `volatile`。关开关时用 `HandlerList.unregisterAll(...)` **真正摘掉**，不能只靠「各 handler 自查配置后 return」——那样发射器会沦为免费 9 格仓库 |
| **`CommandOutput.percent` 收比例** | `/rad status` 里传 `0.72` 会印 `72%`；乘 100 会印 `7200%`。这个 bug 是被 `statusExplainsCoveredAndNoLongerImmune` 抓到的 |
| **护甲「完全免疫」已删，`IMMUNE` 枚举保留** | `RoundResult.IMMUNE` 现在是抗尘埃药专用。`PluginConfig` 硬校验任何材质「权重和 × 系数 ≥ 1.0」直接拒载，旧 `NETHERITE: 1.00` 配置会报错 |
| **HUD 段改名要同步弃用旧常量** | `◆免疫` → `◆抗尘`；旧 `IMMUNE_MARK` 与 `renderLevelBar(..., double)` 重载保留 `@Deprecated`，仅为不打断按字符串匹配的外部插件 |
| **MockBukkit 的 `displayName()` 带方括号** | 断言物品名用 `contains`，别用 `isEqualTo` |
| **「先扣后补」是最容易写出刷物品的地方** | 原实现是「先扣作物 → `addItem` → 放不进背包就把**整组原始 stack** 写回去」，等于作物没扣、药水照掉 ⇒ 背包满时**无限刷药**。而且 `addItem` 可能**部分成功**（药水堆叠 8、背包只剩 3 位时塞进 3 个并返回剩下的），旧代码仍把整瓶再 drop 一次 ⇒ 复制。**结论：涉及「消耗 A 产出 B」的路径一律写成「先给 B，确认成功后再扣 A」**；实在要先扣，回滚必须用计算后的剩余量，绝不能写回原始 stack |
| **取消事件 ≠ 什么都不做** | GUI 里「中心格只收农作物」不能只看 `getCursor()`：Shift+点击（`MOVE_TO_OTHER_INVENTORY`）、数字键（`HOTBAR_SWAP`）、双击收集（`COLLECT_TO_CURSOR`）三条路径的光标都是空的，全部绕过校验。必须按 `ClickType` 分流，对「最终会落到核心容器」的所有路径统一校验。做容器 UI 时请**穷举 `ClickType`**，别只测普通左右键 |
| **`InventoryMoveItemEvent` 要拦双向** | 只拦 `getDestination()` 是核心，漏斗仍能**从核心抽出**作物，加工台会被自动化搬空。source 或 destination 任一为核心都要取消 |
| **`RawSlot` 只对顶层容器成立** | `event.getRawSlot() >= 容器大小` 表示点击发生在玩家背包侧；但此时 `event.getInventory()` 仍返回核心容器。两侧都要判断，别只判 `rawSlot < 9` |
| **RCON 单次只可靠执行一条命令** | 本仓库 `tools/rconlib.ps1` 因首行注释编码损坏而失效（`function` 关键字被吞），需要时临时写独立脚本；`setblock` 到未加载区块会报「That position is not loaded」，先 `forceload add` |

### 10.5 v1.2 排查方法论（怎么把「看起来没问题」的代码查出洞）

v1.2 上线前做了一轮定向排查，从「代码已通过全部测试」的状态里又挖出 **9 个真实缺陷**，
其中 4 个是玩家立刻能感知的（刷物品、免疫名不副实、死亡保留免疫、一次右键出两瓶）。
这一节记的是**方法**，不是结论——下次排查照这个清单走。

#### ① 先怀疑「测试绿」本身

测试全绿只说明「测过的路径是对的」，不说明「路径穷举完了」。这次的两个典型案例：

- **假绿 1（容差掩盖错值）**：`SurvivalBudgetRegressionTest#nightNaked` 期望夜晚裸装 `44s`，
  实际 `37s`。±20% 容差把 37 也兜进去了，所以一直是绿。这个 44 显然来自
  「白天 22s × 2」的**误推**——夜晚伤害和累积同时减半，但倍率增长被拉长，不能线性翻倍。
  **对策**：数值断言要同时满足「容差能兜住实现波动」和「兜不住一个数量级推理错误」；
  拿不准就独立复算一次（写个几十行的裸 Java 主循环，别复用测试自己的 simulate）。
- **假绿 2（断言没覆盖真实差异）**：给「免疫期间腐蚀不涨」写的第一版回归测试，
  在**回退修复后依然通过**——因为 MockBukkit 默认判遮蔽，新旧实现在遮蔽下都走恢复分支，
  测不出差异。改用 `Support.install` 强制露天、并先断言「前提成立（不免疫时确实在涨）」
  之后才真正生效。
  **对策**：每条新回归测试都要做一次**反向验证**（临时把修复改回去，确认测试变红）。
  不做这一步的回归测试，有一半是装饰品。

#### ② 空值 / 边界 / 生命周期三连问

对每个新入口问三句：

1. **空值**：`craft(player, core, anvil)` 是 `public`，命令层和测试都会直接调，
   传 `null` 会 NPE 吗？`Block#getWorld()` 在卸载世界时是 `null` 吗？
2. **边界**：`addItem` 部分成功怎么办？背包满怎么办？数量减到 0 怎么办？
3. **生命周期**：玩家 **quit** 了状态清吗？**death** 呢？**reload** 后旧实例还在被调用吗？
   **开关关掉**后监听器真的摘了吗（还是只是「自查配置后 return」，容器仍可被滥用）？

这次 9 个缺陷里，有 5 个是第 3 条挖出来的。

#### ③ 「文档说的」和「代码做的」逐条对照

很多缺陷不是逻辑错，是**承诺与实现不符**：

- 注释说「免疫期间零累积增长」，代码只挡了伤害 → 玩家看见腐蚀条还在涨。
- 注释说「背包满时把作物放回去」，代码写回的是整组原始 stack → 无限刷药。
- 注释说「关闭开关后行为退回原版」，代码只让 handler 早退 → 发射器成了免费仓库。
- 注释说「死亡/quit 都清免疫」，代码只清了 quit。

**对策**：排查时把注释当成「需求声明」来读，逐条去代码里找对应语句。
找不到的那条，就是缺陷。

#### ④ 多路审计 + 人工复核，别照单全收

本次并行跑了三路独立审计（抗尘埃药代码 / 护甲平衡 / 测试与文档一致性），
交叉验证很有效，但也**报了两条错的**，必须人工复核后才落地：

| 审计结论 | 复核结果 |
|---|---|
| 「取消 `PlayerItemConsumeEvent` 不阻止扣物品，冷却期喝药会白亏」 | **错**。官方 Javadoc 原文：*"If the event is cancelled the effect will not be applied and the item will not be removed from the player's inventory."* 原前提成立。但仍加了 `setReplacement()` 双保险 |
| 「仓库编译不过（缺 `ClickType` import）」 | **错**。审计读到的是编辑中途的中间态，import 一直都在 |
| 「`readFactorMap` 静默忽略畸形配置」 | **对**，已修（列表/裸标量改报错，缺键给提示） |
| 「`nightNaked` 期望值错，实际 37s」 | **对**，已修，并把容差收紧到 ±10% |

审计给的是**线索**，不是结论。凡涉及「API 契约」的判断，一律 `javap` 或查官方 Javadoc 复核。

#### ⑤ 批量文本替换必须抽查

这次用脚本把文档里的 `255` 全局替换成 `265` 时，顺手把
`ACCEPTANCE.md` 里的 RCON 端口 `25565` 改成了 `26565`。
**对策**：批量替换后 `grep` 一遍替换结果里形似「端口/版本号/坐标」的数字，
或把替换限定在更长的上下文串上（先替换 `255 条` 而不是裸 `255`）。

---

### 10.6 v1.3 露天判定稳定性（缓存键的维度错误，本轮踩坑）

**现象**（玩家报的，不是测试报的）：站在平整地面、头顶完全开阔，却被判定为露天持续掉血；
在建筑边缘、门口、台阶处进出时，判定「时有时无」——同一位置站着不动，有时安全有时不安全。

**根因**：`ColumnKey` 把 `sectionY` 编进了缓存键，同时扫描起点取「眼高所在段的段底」。
两处一起，制造了**两个**后果：

1. **同列结果互相覆盖（症状 A）**：同一方块列被不同 y 段各扫一次，每次只从段底往上扫，写入的
   是「从该段底起算」的顶遮挡。若列内该区间没有遮挡，各段算出的哨兵值互不相同且都偏高 →
   `eyeY > topCover` 在两份值之间来回翻转。
2. **重复整列扫描（症状 B）**：默认眼高 1.62 落在第 4 段、蹲下 1.27 落在第 3 段，**蹲下站起
   就换键** → 重新自上而下扫整列。地面附近活动几乎每轮都在扫，主线程开销凭空翻倍。

**判断依据**：顶遮挡是**整列**属性（列内唯一的方块序列决定的），与眼睛高度无关；
眼睛高度只是**查询参数**（`eyeY > topCover`），不是**键的一部分**。
修复后 `ColumnKey(world, sectionX, sectionZ)`，扫描起点 `columnScanStartY()` 取世界底部之下。

| 修复前 | 修复后 |
|---|---|
| 键 = 世界 + x段 + **y段** + z段（每 16³ 段一条） | 键 = 世界 + x段 + z段（每 16×16 列一条） |
| 扫描起点 = 眼高所在段底（`16k + 1`） | 扫描起点 = `world.getMinHeight() − 1`（整列，见 §10.7） |
| 蹲下站起 → 换键 → 重扫 | 列内任意眼高 → 共享同一条缓存 |
| 同列多个哨兵值互相覆盖 → 判定抖动 | 每列一个权威顶遮挡 → 判定稳定 |

**三条回归钉子**（都在 `core/SunExposureCheckerTest`，且**都做过反向验证**）：

| 测试 | 钉的是什么 | 反向验证结果 |
|---|---|---|
| `verticalMovementDoesNotRescanOrFlip` | 列内上下移动（63/64/80 跨 y 段界）不得重扫、不得翻转 | 键改回含 y 段 → **变红** |
| `columnScanCoversBelowEyeHeight` | 扫描必须覆盖整列：高眼位写入的值不得让低眼位误判遮蔽 | 扫描起点改回段底 → 变红 |
| `cacheEntriesAreColumnScoped` | 同一列任意眼高只占 **1 条**缓存，跨段 x/z 各 1 条 | 键改回含 y 段 → **变红** |

**踩坑提醒（本轮实际踩到）**

| 坑 | 事实 |
|---|---|
| **漏判危险 > 误判安全** | 扫描起点若取段底，低眼位会被判成遮蔽 = **该掉血的地方不掉血**；这比「不该掉血却掉」更糟（玩家会在阳光直射下安然无恙，机制整个失效）。任何判定 fallback 都按「宁可多掉血」方向倾斜 |
| **`columnScanStartY()` 不能随手调高** | 注释里写的「不必要也不危险的余量」是**错的直觉**：起点越高，整列扫描越短，但一旦高过列内真实顶遮挡，就会漏判。起点只允许往低处放宽，往高收紧必须同时改缓存值与判据 |
| **测试绿 ≠ 判定对** | 这两个缺陷在 265 条全绿的套件里存活了整整一个版本——因为所有既有测试都用**固定眼高**查询。新增测试必须覆盖「同一位置、眼高变化」这一维度 |
| **Windows 上用 PowerShell 改源文件会毁中文** | `Get-Content -Raw` 默认按 GBK 解码，`Set-Content` 再按 GBK 写回 → 源码里的中文注释全部变成「unmappable character」编译错误。批量改代码要么用编辑器，要么显式 `[System.IO.File]::ReadAllText/WriteAllText` + `UTF8Encoding`，并且**改完 `git diff` 复核** |

**判定链路的其它缓存**：这轮顺带复核了 `DayNightProvider` / `ArmorCalculator` / `CorrosionMeter` /
`HudRenderer`，均无同类「键维度错误」——它们不缓存任何与位置相关的派生量。

---

### 10.7 v1.3.2 负 Y 区间漏判（「0 已在其上」这句注释是错的）

**现象**（实机验收报的，测试没报）：玩家站在 y=-60 的地下竖井底部、头顶一路到 y=319 全是空气，
`/rad status` 却报「遮蔽/豁免维度（安全）」，白天一滴血不掉；同一列把平台改到 y=64 就正常。

**根因**：v1.3 把扫描下界写死成 `MIN_BUILD_HEIGHT(0) - 1 = -1`，注释给的理由是

> 1.21 世界 y 从 -64 起，0 已在其上；更低的方块只可能是深板岩/基岩……

**这句话有两个错误**：
1. 「0 已在其上」混淆了**方块层**与**可站立高度**。1.21 主世界 y 范围是 **-64..319**，
   y<0 是正常可游玩区域（深板岩层、矿洞、竖井、部分出生点），不是「只可能有基岩」。
2. 即便下面全是实心方块的假设成立，扫描下界仍然决定了**读哪些方块**；停在 -1 等于把
   `[-64, -1]` 整段排除在外。

后果链条：无遮挡列的 `topmostCoverY` 从 319 扫到 -1 全空 → 返回哨兵 `startYInclusive - 1 = -2`
→ 判据 `eyeY > topCover` 即 `-60 > -2` **为假** → 判「遮蔽」→ 走恢复分支，白天不掉血。
这是**漏判危险**方向（§10.6 反复强调的那一头）。

**修复**：扫描下界改由世界驱动——

```java
static int columnScanStartY(int worldMinHeight) { return worldMinHeight - 1; }
// 适配层：isExposed(..., world.getMaxHeight(), world.getMinHeight(), predicate)
```

无参重载保留为 `@Deprecated` 的纯内核默认值（`DEFAULT_MIN_BUILD_HEIGHT = -64`），
供不需要 World 的单元测试使用。

**为什么 310 条测试全绿却漏掉了它**：`SunExposureCheckerTest` 的 18 条用例眼高**全部 ≥ 64**
（64 / 65 / 68 / 70 / 71 / 100 / 150 / 200），没有任何一条落在负 Y。测试覆盖面被
「玩家默认在地面以上」的直觉限制住了。

| 坑 | 事实 |
|---|---|
| **注释里的「显而易见」结论要当场验算** | 「世界从 -64 起，所以 0 在其上」听起来天衣无缝，实际把「方块坐标下界」和「玩家正常活动高度」混成一个概念。凡是注释里出现「已在其上 / 必然 / 只可能」这类断言，都要拿实际数据核一遍 |
| **写死常量 vs 世界属性** | 只要判定依赖世界几何（高度上下限、维度），就应该读 `world.getMinHeight()/getMaxHeight()`，不要用常量近似。世界类型可配（`level-type`），自定义高度是会出现的 |
| **测试的取值分布也是覆盖面** | 用例数量涨到 310 不代表维度覆盖了；本轮只需把一条用例的眼高从 64 改成 -60 就能提前一个版本发现。新增判定类测试时，**先问「取值范围的另一端测了吗」** |
| **实机验收不可省** | 该缺陷在任何「地面以上」的自动化场景里都不会出现。真实客户端 + 真实世界生成才是最终裁判（见 ACCEPTANCE.md §B） |
| **反向验证同样适用于新钉子** | 把 `columnScanStartY` 改回 `-1` 后，3 条负 Y 用例立即变红、正 Y 对照仍绿——确认钉子咬的是缺陷本身，而不是顺手写出来的同义反复 |

**回归钉子**：`core/NegativeYExposureRegressionTest`（5 条）——负 Y 露天、负 Y 遮蔽、
世界最低层 `y=-63`、正 Y 对照、扫描起点契约。另把 `SunExposureCheckerTest` 里 4 处
写死 `(0 - 1)` 的扫描格数断言改为 `columnScanStartY(MIN_HEIGHT)` 派生，避免把错误下界
再次固化成「期望值」。

### 10.8 v1.4 品牌识别：判断方向与「未实测等于未验证」

plan.md §7 原先写的是「类探测作兜底、`getName()` 为主」。落地时**把主次反了过来**，原因值得记录：

| 坑 | 事实 |
|---|---|
| **`getName()` 证明不了任何能力** | 它只是一个分支服务端可以随意改写的字符串。判断「Paper API 在不在」应该问类存在性——那是编译期事实。计划里的「兜底」其实是唯一可靠的一手证据 |
| **Folia 的判定必须排在 Paper 之前** | Folia 是 Paper 分支，`DamageSource` 同样可加载。若先判 Paper，Folia 会被误判成「可运行」→ 启用后主循环直接抛 `UnsupportedOperationException`，且抛出点在调度器而非插件装配代码，堆栈很难读。`ServerBrandTest#foliaWinsOverPaperClass` 钉住这一点（反向验证：去掉优先判断后 2 条用例变红） |
| **「拒绝」比「放行后崩」更适合本次的两条分支** | Spigot 的失败形态是 `onEnable` 抛 `NoClassDefFoundError`（常在类初始化期间），Folia 是「启动成功但完全不工作」。两者对管理员都是**不可诊断**的；启动首步给中文结论的收益远大于「尽量让插件装上」 |
| **但 unknown 不能拒绝** | 判据的可靠性与覆盖面成反比：越保守地拒绝，越多小众分支装不上。因此 unknown **放行**并在日志/status 标注「未实测分支」，把判断权交回管理员 |
| **缓建调参框架也是一种工程决定** | §7.2 里唯一随品牌变化的维度是主线程压力特征，而本插件主线程稳态已近零开销。没有跨服务端实测数据就按品牌改 `tick-interval`/缓存 TTL，等于用配置复杂度换猜测。见 plan.md §7.6 的恢复条件 |

#### 10.8.1 ★ 单测全绿 ≠ 那段代码被走到过（Folia 死代码）

**这是本轮最有价值的一条教训，比上面所有判断方向都重要。**

v1.4 首版实现完成后：`ServerBrandTest` 11 条 + `ServerBrandWiringMockBukkitTest` 3 条全绿，
反向验证也全做了。看代码，`guardServerBrand()` 在 `onEnable` 第一行，Folia 分支会在
`enable` 后立刻 `disablePlugin` 并打印三行中文原因——**逻辑无懈可击**。

真机在 Folia 1.21.11-14 上跑，结果是：

```
[DirectoryProviderSource] Error loading plugin: Could not load plugin 'RadSurvival v1.0.0-SNAPSHOT'
as it is not marked as supporting Folia!
```

**插件压根没被载入。** `onEnable` 一行都没跑。那个精心写的 Folia 分支是**死代码**。

**为什么所有测试都没发现**：

| 测试 | 它实际验证的 | 它验证不到的 |
|---|---|---|
| `ServerBrandTest` | `detect("Folia", probe)` 返回 `FOLIA` | 这个返回值**会不会被读到** |
| `ServerBrandWiringMockBukkitTest` | 在 MockBukkit（Paper 语义）上插件正常启用 | Folia 的**加载阶段**拦截（MockBukkit 没有这层） |
| 反向验证 | 改动会让**断言**变红 | 断言通过时**生产路径**是否可达 |

三者都停在「函数返回值」这一层，而缺陷在「这个函数会不会被调用」——**测试没有覆盖的错误层级**。

**根因**：Paper/Folia 在 `plugin.yml` 缺省 `folia-supported` 时，于 **provider 注册阶段**
（类加载之前）直接拒绝。这与 Spigot 的失败形态**根本不同**——Spigot 会加载并执行 `onEnable`，
只是随后抛 `NoClassDefFoundError`：

| 分支 | 拒绝发生的位置 | `onEnable` 是否执行 |
|---|---|---|
| Spigot | 插件类内部（缺类） | ✅ 会执行，然后崩 |
| Folia（未声明） | **provider 注册，早于类加载** | ❌ **完全不执行** |

**同一个「防御分支」在两个服务端上的可达性完全不同**——这是设计时完全没想到的。

**修复**：`plugin.yml` 增 `folia-supported: true`。注意这**不表示支持 Folia**，
只是允许插件被载入，好让我们的提示接管发言权：

```
[RadSurvival] 检测到服务端 Folia（类探测），本插件无法在此运行，已自动禁用。
[RadSurvival] 原因：Folia 使用区域化线程模型，全局调度器任务（主循环 / HUD / 露天异步补扫）在其上不可用。
[RadSurvival] 请改用 Paper 1.21.11（或 Leaf / Purpur 等 Paper 分支）后重新挂载本插件。
```

复验：三条提示全部弹出；**同时重跑 Paper 与 Leaf，行为无任何变化**（确认该字段无副作用）。

**推广到所有防御性代码**：凡是「检测到不支持 → 主动拒绝/降级」的逻辑，都要问一句
**「服务端会不会在跑到我这行之前就把我拦掉」**。这类逻辑的共同特征是：
它不是业务逻辑，而是**关于运行环境的断言**；而运行环境的某些行为（加载阶段拦截）
发生在你的代码存在之前。MockBukkit 跑在 Paper 语义上，天然测不到别的分支的加载阶段行为。

**取舍**：给一个明确不支持的分支加 `*-supported: true` 是反直觉的，容易被后来者当成错误
「清理」掉。所以 `plugin.yml` 里写了足量注释说明「这个 true 是为了让提示生效，不是功能支持」。
改它之前请先读 ACCEPTANCE §M.2。

#### 10.8.2 Leaf 推翻了「类探测优先可以逐步取代名字匹配」

实测 Leaf 179 时，`platform` 行是 `Leaf（server.getName()：getName=Leaf）`——走的是**名字匹配**，
不是类探测。原因：Paper 系分支的 `damage` 类由 **paperclip 在启动时重映射/注入**，
插件 `onEnable` 阶段的类加载器未必能 `Class.forName` 到 `DamageSource`。

| 坑 | 事实 |
|---|---|
| **「主判据」不等于「唯一判据」** | 类探测优先是**容错**设计，不是「名字匹配可以删」。在走不到类探测的分支上，唯一名匹配（purpur/leaf/folia）是**唯一**能给出精确分支名的证据 |
| **unknown 兜底因此是必需的** | 如果因为「类探测优先」就把名字匹配当成冗余删掉，所有走不到类探测的分支都会掉进 unknown；反过来如果把 unknown 也拒了，这些分支就全装不上。两者的存在互为前提 |
| **识别来源必须展示** | `platform` 行输出「（类探测）」还是「（getName）」不是装饰——它让人一眼看出**这条识别结论有多可靠**。将来排查「为什么这个分支被判成 X」时，来源是第一个要看的信息 |

#### 10.8.3 Spigot 与 Purpur：未实测就是未实测

| 分支 | 状态 | 为什么没测 |
|---|---|---|
| **Spigot** | 仅隔离类加载验证 | 官方从不发布预编译 jar（需 BuildTools 自行构建），源码仓库对外返回 HTTP 451。改用**屏蔽 `DamageSource` 的受限 ClassLoader** 验证识别逻辑（`ServerBrandSpigotIsolatedTest`），但**明确不断言**「真 Spigot 上 `onEnable` 会执行到拒绝分支」——被 Folia 教训过之后，这种推断不该写成测试 |
| **Purpur** | 未实测 | `purpurmc.org` 主站 / CI / Maven 仓库全部超时，二进制端点限速约 1.6 KB/s（52 MB 需 8.6 小时）。构建元数据可达但下载不可行 |

**文档口径**：两者都保持「未实测」，不因「识别逻辑看起来对」就升级为「已验证」。
ACCEPTANCE §M 与 ADVANCED §12.1 的支持矩阵表与此严格一致。
补齐方法：在能访问对应下载源的机器上跑 `test-servers/run-smoke.ps1 -Server purpur`（脚本已备好）。

**落地形态**：`core/ServerBrand`（纯 Java，不引用 Bukkit，`ClassProbe` 为注入点）
+ `RadSurvivalPlugin#guardServerBrand`（`onEnable` 首步）+ 启动日志 `平台 ·` 行
+ `/rad status` 的 `platform` 行 + `plugin.yml` 的 `folia-supported: true`。
**未触碰**判定数学、`RadiationServices` 装配与 `ScanDispatcher` 注入点——原计划预估
「涉及调度抽象」在「只做识别+防御」的范围下并不成立。

**回归钉子**：`core/ServerBrandTest`(11)、`core/ServerBrandSpigotIsolatedTest`(3)、
`mockbukkit/ServerBrandWiringMockBukkitTest`(3)。
四项反向验证记录见 CHANGELOG v1.4.0「测试」节。

**跨分支冒烟**：`test-servers/run-smoke.ps1`（每分支独立目录/端口/JVM，RCON 校验 `platform` 行）。
结论见 ACCEPTANCE §M。**新增 Paper 分支支持声明前，先跑它。**

### 10.9 v1.4.1 制药台结构简化为竖列三格（需求变更类改动的注意点）

用户要求把「发射器 + 上方铁砧 + 同层 8 邻原木」的 3×3 平面结构，改成竖着叠的三格。
这次改动**没有缺陷**，但有几处只有做过一遍才知道的地方，记下来：

| 坑 | 事实与结论 |
|---|---|
| **结构变更首先是一次「公共 API 变更」** | `DustCraftStructure.validate` 是 `public` 且被两个测试类直接调用。改签名（2 参 → 3 参）会让**测试编译失败**——这是好事，编译错误把「哪些地方依赖旧口径」全指出来了。不要为了「保持兼容」保留旧重载：一个判 2 格、一个判 3 格的重载会让后来者误用，而结构只有一种定义 |
| **删常量要连带删它的使用者** | `RING_FACES` 被 `inspect()`、`AntiDustChainMockBukkitTest`、`BugHuntRegressionTest`、`DustCraftStructureMockBukkitTest` 四处引用。删常量后**必须**把这三个测试夹具从「核心 + 上方铁砧 + 一圈原木」改成「核心 + 上方铁砧 + 下方铁块」，否则测试会以一种很奇怪的方式失败（在 `buildStructure` 里就红了，看不出与结构规则的关系） |
| **`isWood()` 留着比删掉更安全** | 它已不参与生产判定，但仍被 `DustCraftStructureMockBukkitTest` 引用（`Tag.LOGS` 口径是有价值的既有断言）。**保留 + javadoc 注明「生产路径不再调用」**，比删掉后让引用方各自复制一份 `Tag.LOGS` 判断要好。判据：删掉会不会迫使别人重复实现同一个纯函数 |
| **「失败诊断」是结构变更里最容易漏的一半** | 旧诊断会报「外围一圈必须全是原木，缺少：EAST=…」；新结构必须在 `validate` 里加上「正下方必须是铁块（当前：XXX）」这条。玩家搭错时看到的第一句话就是诊断，**结构改了而诊断没改 = 玩家永远不知道自己错在哪**。测试要断言诊断**点名了具体方块类型**，不只是 `isFalse()` |
| **新增结构约束要检查「旧存档/旧搭建」的过渡** | 存量服务器上已经摆好的制药台会**直接失效**（下方是空气/泥土，不是铁块）。这类变更必须在 CHANGELOG 的「升级注意」里写清**修哪一格**（本例：保留铁砧与发射器，只在发射器正下方补一块铁块），而不是笼统写「结构已变更」 |
| **测试夹具比测试断言更容易腐化** | 三个测试类各有自己的 `buildStructure`。结构一改，三个夹具都要动，但**只有断言会告诉你改对了没**——夹具改错时测试可能变绿（比如忘了摆铁块、而恰好没有一条用例检查「结构成立」）。改夹具后**先跑一遍全量**，确认条数没变（333）而不是只跑单个类 |
| **文档里的结构描述分布在 5 个地方** | README 的搭法+ASCII 图、ADVANCED §3.4 与排错表、DEVELOPMENT 包树与 §10.4、ACCEPTANCE 结构核对表、`config.yml` 段落注释，外加启动日志与 `/rad dust help` 两处**运行期文案**。改结构时逐处对照，**运行期文案最容易被忘**（玩家看不见文档，只看得到 action bar 和 help 输出） |
| **PowerShell 批量替换会毁掉中文编码** | 本次想用 `(Get-Content -Raw) -replace '332 条','333 条' \| Set-Content` 批量改测试基数，结果**整份文档的中文全部变成乱码**（`Set-Content` 默认按 ANSI/GBK 写回，而源文件是 UTF-8）。`git checkout` 恢复后改用逐处编辑。**结论：中文文档一律不批量替换**，用编辑工具点名改；非要脚本化就必须显式 `-Encoding utf8` 并在替换后校验首行中文 |

**这次改动「为什么没有缺陷」**：结构判定是纯函数、只读、无状态，改动边界清楚（读两格变读三格），
且不在结算链路上——所以没有 v1.1/v1.2 那种「承诺与实现不符」的空间。
判断一次改动风险高低，可以先问：**它碰了「先累后打」「无敌帧」「不双重减免」这三条里的任何一条吗？**
没碰，就基本不会有隐性缺陷；碰了，就必须按 §10.5 的清单走一遍。

**验证记录（做到哪一层，如实标注）**：

| 层 | 结论 |
|---|---|
| 纯函数层（`DustCraftStructureMockBukkitTest` 12 条） | ✅ 通过。`isBase` 只认 `IRON_BLOCK`；三类问题（核心不对/缺铁砧/缺铁块）一次性全报 |
| 真实方块层（`AntiDustChainMockBukkitTest#structureRecognition`） | ✅ 通过。三格齐全→成立；拆上方铁砧→不成立；拆下方铁块→不成立**且诊断点名 `AIR`**；`STONE` 同样被拒；东侧从 `OAK_LOG` 改 `AIR` 仍成立（**这条是「原木环已移除」的钉子**） |
| 端到端（`craftProducesPotion` 等） | ✅ 通过。敲铁砧→出药、作物 −1、木棍不消耗、档位正确 |
| 全量回归 | ✅ `Tests run: 333, Failures: 0, Errors: 0, Skipped: 0`（JDK 21） |
| jar 内容一致性 | ✅ 内嵌 `config.yml` 与 `src/main/resources/config.yml` **SHA-256 逐字节相同**（`84CBE33A…C354B`），新注释确实进了产物 |
| 真实客户端搭建 + 敲击 | ❌ **未做**（本环境无 1.21.11 客户端，同 §10.8.3 的「未实测就是未实测」口径） |

> **没有做反向验证的地方，也要写清**：本次是**需求变更**而非缺陷修复，没有「把 bug 改回去」
> 这个动作可做。替代做法是上面的「契约钉子」——例如「东侧改 AIR 仍成立」这条，
> 只要把 `validate` 改回带环校验就会立刻变红（我在改夹具时正是靠它确认原木环真的不再参与判定）。
> 这与 §8.3「回归钉子必须反向验证」的要求**不等价**，文档里不要混为一谈。

### 10.10 v1.7 上端升到 26.4.1 + 更新器（本轮踩坑）

**① 26.4 改了一个同名方法的参数类型，两种写法无法同时编译**

`Consumable.Builder#sound(...)`：1.21.11 与 26.3 都是 `sound(net.kyori.adventure.key.Key)`，
26.4 起变成 `sound(org.bukkit.Sound)`。**方法名没变、参数类型变了**，于是

- 按 1.21.11 写 `sound(Key.key("minecraft:..."))` → 26.4 前向编译报
  `incompatible types: Key cannot be converted to Sound`；
- 按 26.4.1 写 `sound(Sound.ENTITY_GENERIC_DRINK)` → 1.21.11 基线编译立刻报同一句反向错误。

这不是「加个重载就好」，是**两端 API 不可通约**。做法是签名探针 + 反射：

```java
if (trySound(builder, Key.class, Key.key("minecraft:" + soundKey))) return;
if (trySound(builder, Sound.class, Sound.valueOf("ENTITY_GENERIC_DRINK"))) return;
// 两条都不成立 → 只警告一次，降级为原版默认音效
```

`Sound.valueOf(String)` 这个**静态查表**方法三段版本都有，所以参数可以正常构造；
被反射的只有 `sound(...)` 这一次调用。探针工具 `tools/probe-consumable-sound.java`
可离线打印每个版本实际存在的签名（见 ACCEPTANCE §P）。

> **教训**：前向编译守卫抓到的是「编译级」漂移。同名不同参这类改动，只能靠
> 「上端也编一遍」发现——只在 1.21.11 上构建、真机跑 26.4 时才会炸在运行期，
> 而那时报的是 `NoSuchMethodError`，比编译错误难查得多。

**② 26.4 与 26.4.1 是两条并行发布线，不是「26.4 的补丁」**

`fill.papermc.io` 上 `26.4` 停在 build 71（ALPHA），`26.4.1` 从 build 94 起（BETA）。
所以 `MAX` 取 **26.4.1**，而不是 26.4——否则「26.4.1 也在 26.4 线上」这个事实会让
上端判定错位。两个端点都做了真机冒烟，日志都打印「已验证区间内」。

**③ 更新器最大的坑：把「看起来能用」当成「能用」**

更新器的诱惑是把下载的 jar 直接覆盖进 `plugins/` 然后热加载。这条路
**在 Paper 1.20.5+ 之后基本不可行**（插件装载管线重写，`PluginRemapper` 会缓存
`.paper-remapped/`）。真做出来的是「这次恰好成功、下次莫名失败」的东西。所以：

- 只搬文件，**不热加载**、**不自动重启**，装完明确打印「重启后生效」；
- 下载 → 临时文件 → SHA-256 → 读 `plugin.yml` 验 `name`/`version` → `ATOMIC_MOVE`；
  任何一步失败都**不动现有 jar**（留 `plugins/RadSurvival.jar.bak` 可回滚）；
- 版本号只比数值：`2026-12-31-10` 必须大于 `2026-12-31-3`。按字符串比会得出
  「10 < 3」→ 永远认为已是最新 → **静默不工作**，这是最难查的一类故障。

**④ `plugin.yml` 里的 `${project.version}` 不加过滤会原样进 jar**

更新器工程新建时漏了 `<resources><filtering>true</filtering></resources>`，
真机日志直接显示 `RadSurvivalUpdater (${project.version})`。主工程早有这条配置，
新工程要单独加——**新工程的第一件事是把「已在主工程验证过的构建配置」抄全**。

**⑤ 资产下载超时：120s 不够，且一次失败会白等一整个周期**

真机验证时遇到 `下载或安装失败：request timed out`——1.8 MB 的 jar 在抖动链路上
跑了 122 秒撞上请求超时。改为**资产下载单独 300s 超时 + 失败重试一次**（API 元数据请求
仍是短超时，它不该占着线程）。这类参数只有真机跑才会暴露：单测里的假来源永远秒回。

**⑥ 跑完前向编译后，基线构建必须 `clean`**

`mvn -Platest-api compile` 会把 `target/classes` 编成 **v69** 字节码；紧接着跑
`mvn package -DskipTests`（不带 `clean`）时，JDK 21 的 javac 读不了这些类，报一片
`cannot access com.ft.radsurvival.core.X`（真正的根因在下一行：class file has wrong version 69.0）。
**两条编译路径之间一律 `clean`**；CI 里 "Restore JDK 21 and rebuild" 那一步也是 `clean package`。

**⑦ 本机验证时 HTTPS 报 `PKIX path building failed`**

不是代码问题：JVM 信任库不含环境的 TLS 拦截根证书。验证时临时加
`-Djavax.net.ssl.trustStoreType=WINDOWS-ROOT` 让 JVM 使用 Windows 证书存储即可。
**这类环境问题必须写进文档**，否则服主遇到只会以为是插件坏了。

---

## 11. 后续方向（plan.md 文末候选）
1. ~~**§7 服务端品牌自适应 Profile**（Folia/Spigot 防御识别）~~ —— **v1.4 已完成「识别 + 防御」**；
   仅「按品牌调参」（§7.3 三层优先级 / `profiles.<brand>`）仍缓建，见 plan.md §7.6。
   重新引入的前提是拿到跨服务端实测差异，而非设计上的完整度。
2. **§4.1 辐射病模式**——腐蚀阶段挂 Debuff，挂点在 `CorrosionMeter` 的阶段回调。
3. **§4.2 防护装备体系**——建议以 `ProtectionProvider` SPI 接入，与 `ArmorCalculator` 并列。

新增玩法时请优先复用 `RadiationServices` 装配，不要在 `RadSurvivalPlugin` 里堆逻辑。

---

## 12. 交接说明（给下一位维护者）

**当前状态**：M1–M4 完成并实机验收；命令层与日志优化已完成并验证；构建混淆已评估并
**明确放弃**；v1.1 判定链路加固已完成；v1.2 护甲削弱 + 抗尘埃药已完成；
v1.3 露天判定稳定性修复已完成；v1.3.1 全量缺陷排查（17 项）已完成；
**v1.3.2 负 Y 露天判定漏判修复已完成**；**v1.4.0 品牌识别与防御分支已完成（332 条测试全绿）**；
**v1.7 版本区间上移到 1.21.11–26.4.1、新增 `updater/` 自动更新器已完成（主工程 408 条 + 更新器 41 条全绿）**；
CI/CD 自动发行已上线（`RadSurvival-<年>-<月>-<日>-<序号>.jar`）。

**产物从哪里拿**：CI/CD 上线后**以 Release 为准**，不要再用本地目录当发布源。

```
GitHub Releases（唯一发布源）
  └── RadSurvival-<yyyy>-<MM>-<dd>-<N>.jar  +  .jar.sha256
```

本地构建仍产出 `target/RadSurvival.jar`（版本号 `1.0.0-SNAPSHOT`），仅用于自测与实机冒烟。
`test-server/`（单服验收）与 `test-servers/`（跨分支冒烟，v1.4 新增）都**不入库**，
验证脚本在 [tools/](tools/) 与 [test-servers/](test-servers/)。

**接手后第一件事**：跑一次 `mvn -B clean package` 确认 408 条全绿；再跑一次 `-Platest-api` 前向编译（JDK 25）；最后跑 `mvn -B -f updater/pom.xml package` 确认 41 条。

> ⚠️ **必须用 JDK 21**：本机若默认 JDK 是 25，MockBukkit 的 127 条用例会以
> `NullPointerException: No jar file selected` 全体报错（`MockBukkitConfiguredPluginClassLoader`
> 走 ByteBuddy 反射注入，JDK 25 下类加载失败），**与代码无关**。
> 跑法：`$env:JAVA_HOME="D:\java21"; mvn -B test`（或 `-Dmaven.compiler.release=21` 之外显式指定工具链）。

> 文档改动不涉及代码，产物无需重建。

**改动入口速查**

| 想改什么 | 去哪里 |
|---|---|
| 伤害数值 / 曲线 | `core/RadiationMath`（纯函数，改完跑 `SurvivalBudgetRegressionTest`） |
| 判定过滤条件 | `core/RadiationTask` 的过滤链（①~⑦ 链路见 §3） |
| 露天判定/缓存策略 | `core/SunExposureChecker` + `config.yml` 的 `async-exposure-scan`（v1.3：缓存的键必须是判决真正依赖的轴——顶遮挡只与 x/z 列有关；v1.3.2：扫描下界必须由 `world.getMinHeight()` 驱动，不能写死常量） |
| 外部伤害与原版护甲的交互 | `listener/SunRadiationListener`（门控 + `classify`） |
| 新增配置项 | `config/PluginConfig` + `src/main/resources/config.yml` **两处都要改**，并跑配置校验测试 |
| 新增子命令 | `command/SubCommand` 枚举 → `RadCommand` 的 `onCommand` / `onTabComplete` |
| HUD/播报表述 | `feedback/HudRenderer`（纯函数，有单测）、`feedback/FeedbackService` |
| 对外 API | `api/RadSurvivalApi`（只加方法不改签名，保持二进制兼容） |
| 启动/重载日志 | `core/RadiationServices#describeFlags`（唯一口径来源，勿在别处拼配置摘要） |
| 服务端品牌识别 / 支持矩阵 | `core/ServerBrand`（判定逻辑纯 Java，加分支只需动枚举与 `detect`；新用例进 `ServerBrandTest`）。**注意**：品牌**不参与任何数值决策**，不要为它加 `if (brand == …)` 分支到判定链路里 |

**改代码前必读**：§3「三条口径」（先累后打 / 无敌帧 / 不双重减免）、§10 踩坑记录。
这些是历史上出过真实故障的地方。

**不要做的事**

- 不要给 `RadSurvivalPlugin` 加 `final`（MockBukkit 无法子类化）。
- 不要加 `-dontpreverify` 或任何 ProGuard 混淆（§10.1）。
- 不要让 `core`/`config` 依赖 Bukkit 服务做重逻辑（会毁掉纯单测能力）。
- 不要绕过 `DamageApplier` 直接调 `player.damage()`。
- 不要在监听器里缓存 `plugin.services()`（reload 会换实例）。
- 不要监听 `PlayerLoginEvent`（会禁用服务端 re-configuration API，见 §10.3）。
- 不要在异步线程读方块/区块/玩家状态（会触发 Paper 线程断言）。
- **不要删 `plugin.yml` 的 `folia-supported: true`**（v1.4）。它看起来是「声明支持 Folia」，
  实际是为了让 Folia **先载入插件**、好让 `guardServerBrand()` 打出中文拒绝原因并自我禁用；
  删掉它 Folia 会在加载阶段消失于一句英文报错里，我们的提示成为死代码（§10.8.1）。
  同理：**不要给未知分支加 `*-supported: false` 式的「拒绝」**，那会让小众分支全装不上。
- **不要因为「类探测优先」就删掉 `ServerBrand` 里的名字匹配**（§10.8.2）。
  Leaf 等分支上 paperclip 重映射导致 `DamageSource` 在 `onEnable` 阶段探测不到，
  名字匹配在那条路径上是**唯一**能给出精确分支名的证据。

**待办候选**：见 §11（§7 品牌自适应 Profile 优先级最高）。

---

## 13. 扩展点速查（按需求找位置）

### 13.1 常见改动配方

| 需求 | 改哪里 | 连带要改 | 验证方式 |
|---|---|---|---|
| 加配置项 | `PluginConfig` 的校验 + record | `config.yml`（**两处必须同步**） | `PluginConfigValidationTest` + `/rad reload --dry-run` |
| 加子命令 | `SubCommand` 枚举 | `RadCommand.onCommand` / `onTabComplete` 两个 switch | `RadCommandMockBukkitTest` |
| 调伤害公式 | `RadiationMath`（纯函数） | — | `SurvivalBudgetRegressionTest` 会失败 → 说明预算表要重排 |
| 改盔甲模型 | `ArmorCalculator` | `config.yml` 的 `armor.*` | `ArmorCalculatorTest` |
| 改腐蚀放大曲线 | `RadiationMath` 的 curve 分支 | `corrosion.curve` 合法值集合 | `RadiationMathTest` |
| 改 HUD 显示 | `HudRenderer`（纯函数） | 新宽字符要加进 `WIDE_SYMBOLS` | `HudRendererTest` |
| 加表现层效果 | `FeedbackService` | 用完要能在 `shutdown()` 解绑 | `CorrosionStageFeedbackMockBukkitTest` |
| 改露天判定 | `SunExposureChecker`（内核）+ 适配层 | **缓存键必须只含判决真正依赖的轴**（v1.3：顶遮挡只与 x/z 列有关）；异步路径见 §3.1 / §8 | `SunExposureCheckerTest`（含 `verticalMovementDoesNotRescanOrFlip`、`columnScanCoversBelowEyeHeight`、`cacheEntriesAreColumnScoped`） |
| 加对外事件 | `api/` 包 | 只加不改，保持二进制兼容 | `RadiationExposureEventChainTest` |
| 改抗尘埃药档位/作物 | `config.yml` 的 `anti_dust.levels` | 档位顺序即优先级，重复作物会拒载 | `PluginConfigValidationTest` + `AntiDustChainMockBukkitTest` |
| 加一个新的「自制物品」 | `item/` 包（照 `DustItemFactory`） | 基底材质 + PDC 标识 + 组件；**不能造新 ID** | 物品工厂测试（PDC 往返 / 组件存在） |
| 加一个新的多方块结构 | `item/` 包（照 `DustCraftStructure`） | 纯 `Material` 判定与真实方块读取要分两层；**改结构必须同时改诊断文案**（见 §10.9） | 必须放 `mockbukkit/`（Tag 需注册表） |
| **改既有多方块结构**（v1.4.1） | `DustCraftStructure.validate` + `inspect` | README 搭法/ASCII 图、ADVANCED §3.4+排错表、DEVELOPMENT 包树+§10.4、ACCEPTANCE 核对表、`config.yml` 注释、**启动日志与 `/rad dust help` 两处运行期文案**、CHANGELOG「升级注意」里写清存量建筑怎么改 | `DustCraftStructureMockBukkitTest` + 三个测试类的 `buildStructure` 夹具；改完跑**全量**确认条数 |

### 13.2 可直接注入的测试缝

| 缝 | 位置 | 用途 |
|---|---|---|
| `RadiationTask.ExposureResolver` | 露天判定 | 绕开 MockBukkit 未实现的 `BlockData#isOccluding` |
| `DamageApplier.DamageExecutor` | 真实掉血 | 绕开 MockBukkit 未实现的 `damage(double, DamageSource)` |
| `SunExposureChecker.ScanDispatcher` | 异步补扫 | 单测注入直连/队列执行器，生产传 `runTaskAsynchronously` |
| `SunExposureChecker` 的 `LongSupplier nanoClock` + `ttl`/`maxEntries` | 缓存 TTL / 容量 / v1.3 列粒度 | 假时钟推进测过期；`cachedEntries()` 断言列粒度不随眼高增长 |
| `SunRadiationListener` 的 `LongSupplier clock` | 时间窗判定 | 免 sleep 测窗口过期 |
| `DustImmunity` 的 `LongSupplier clock`（v1.2） | 免疫窗口 | 免 sleep 精确测边界（`DustImmunityTest`） |
| `CorrosionMeter` 阶段回调 | 阶段播报 | 记录/断言跨阈值 |
| `ServerBrand.ClassProbe`（v1.4） | 「某个类在不在」 | 纯函数式注入，控制探测结果即可模拟任意分支；**不需要真服务端**。生产传 `ServerBrand#defaultProbe()` |
| `ServerBrand` 的整类判定 `detect(name, probe)`（v1.4） | 分支识别 | 两个入参都是纯值，连 Bukkit 都不需要 |
| 受限 `URLClassLoader`（v1.4，仅测试） | 「整条 classpath 少一个类」 | `ServerBrandSpigotIsolatedTest` 用屏蔽 `DamageSource` 的加载器模拟 Spigot；这是**测试侧**手法，生产无对应缝 |

> 除这些缝之外，**过滤链 / 腐蚀步进 / 免疫短路 / 事件链 / 伤害全部走生产代码**——
> 测试不是在测替身。加新缝时请守住这条，别把核心逻辑也 mock 掉。
>
> ⚠️ **注入缝的默认值会影响测试能不能测出东西**：`Support.Fixture.exposed` 默认
> `true`，但**直接 `MockBukkit.load(RadSurvivalPlugin.class)` 得到的生产 `ExposureResolver`
> 在 MockBukkit 里恒判遮蔽**（`BlockData#isOccluding` 未实现）。所以想在测试里观察
> 「露天才发生」的行为（腐蚀累积、辐射掉血），**必须走 `Support.install(...)`**，
> 否则新旧实现在遮蔽分支下行为相同，测试会「怎么改都绿」（详见 §10.5 ①）。

### 13.3 reload 时必须成对处理的东西

`/rad reload` 会**整体重建** `RadiationServices`，凡是「注册到旧实例上的回调」都必须解绑，
否则旧实例被持续调用（内存泄漏 + 日志重影 + 双重播报）。

| 注册 | 解绑 | 守它的测试 |
|---|---|---|
| `CorrosionMeter.addStageListener(...)` | `removeStageListener(同一个引用)` | `DamageChannelAndReloadMockBukkitTest` |
| `DamageApplier.setDamageFeedbackHook(...)` | `setDamageFeedbackHook(null)` | 同上 |
| `PlaceholderBridge.registerIfAvailable(...)` | `PlaceholderBridge.unregister()` | 同上（无 PAPI 时验证静默） |
| HUD/BossBar 周期任务 | `cancel()` + 移除 BossBar | `CorrosionStageFeedbackMockBukkitTest` |
| `DustCraftGui` / `AntiDustListener`（v1.2，**只注册一次**） | reload 复用实例：清冷却 `clearCooldowns()` + **换绑 factory** `dustGui.rebind(newFactory)`；**关闭开关时**改用 `HandlerList.unregisterAll(...)` 真正摘除 | `AntiDustChainMockBukkitTest` |
| `DustImmunity`（v1.2） | `services.shutdown()` 调 `clearAll()`；另外 death 与 quit 也要 `clear(uuid)` | `DustImmunityTest` |

> **为什么 reload 也要换绑 factory**：`DustCraftGui` 构造时注入的 `DustItemFactory`
> 内含当时的 `PluginConfig`。只复用实例不换绑，会出现「判定用新配置、产出用旧配置」——
> 改了档位表的减免/时长/作物归属后，合成出的药水 Lore 与 PDC 仍是旧值。
> 这是 §13.3 里唯一一个「监听器不用重建、但它持有的对象要换」的例子。

**写法约定**：构造函数里把回调存成字段（`hookRef` / `stageRef`），解绑时用**同一个字段**，
不要现场写新的 lambda——新 lambda 的引用不同，`remove` 会静默失败。

---

## 14. 架构决策记录（ADR 摘要）

只记「为什么这样选」和「什么情况下该推翻它」。

### ADR-1 伤害走 `DamageType.GENERIC` + 结算瞬间摘甲

- **背景**：需要伤害不被原版护甲二次减免，但 1.21.11 没有能表达「无视护甲」的稳定伤害类型。
- **选择**：`damage(amount, DamageSource)` 前后把四件盔甲从装备槽移出/放回。
- **代价**：每次结算有 2 次装备槽写入；必须在 `onDisable` 兜底还原（`restoreSuspendedArmorAll()`）。
- **推翻条件**：若未来 Paper 提供稳定的「忽略护甲」伤害属性，立即改用，摘甲机制整体删除。

### ADR-2 不用 `PlayerLoginEvent`

- **代价**：玩家数据只能在 `PlayerJoinEvent` 恢复，比登录阶段晚。
- **原因**：监听登录事件会让 Paper 禁用 re-configuration API（`[HorriblePlayerLoginEventHack]`），
  对需要 `/reload config` 的服务器是硬伤。
- **推翻条件**：Paper 移除该限制，且确有「join 前就要拦截」的需求。

### ADR-3 腐蚀值内存权威 + 每轮变化即写 PDC

- **选择**：内存是唯一真值，PDC 只是持久化副本；值变化就写，不等 quit。
- **代价**：写放大（仅变化时写，且免疫/满值玩家零写）。
- **推翻条件**：出现高频写入导致的 TPS 问题（届时改为节流写 + `onDisable` 强制刷盘）。

### ADR-4 露天扫描异步化的边界

- **选择**：只把**方块扫描**放异步；`damage()` / 事件 / 粒子 / actionbar / PDC 全留主线程。
- **原因**：Paper 对异步读区块有断言，异步触达玩家状态会直接抛异常。
- **兜底**：异步任务内异常一律吞掉、不发布、下轮重试（宁可慢一轮，不可污染主线程）。

### ADR-5 发布产物用 shade+relocate 而非 `libraries:`

- **背景**：Paper 的 `libraries:` 走 `maven-central.storage-download.googleapis.com`，
  本环境被重置 → `Error resolving libraries` → 插件**直接拒载**。
- **选择**：默认 fat jar，Caffeine/Configurate 等 relocate 到 `com.ft.radsurvival.lib.*`。
- **代价**：产物 ~1.9 MB。
- **推翻条件**：目标服务器环境能稳定访问该镜像，且希望减小下载体积 → 用 `-Plibraries-channel`。

### ADR-6 抗尘埃药用「原版基底 + PDC」，不造新物品（v1.2）

- **背景**：需求要一个全新物品。但 Bukkit 与数据包都**不允许**插件注册新物品 ID。
- **选择**：`HONEY_BOTTLE` 基底 + `DataComponentTypes` 覆盖名称/Lore/堆叠/外观/饮用动作
  + PDC `radsurvival:dust_level` 存档位语义。工具物品（木棍）只作触发钥匙，不消耗。
- **代价**：物品在创造模式物品栏里不可搜索（需 `/rad dust give` 或实机合成）；
  `HONEY_BOTTLE` 自带的原版饮用音效需要接受。
- **推翻条件**：Paper 提供稳定的自定义物品注册 API（届时迁移，PDC 标识可保留作兼容）。

### ADR-7 冷却靠取消 `PlayerItemConsumeEvent`（v1.2）

- **背景**：冷却有两种写法——原版 `USE_COOLDOWN` 组件，或插件自管。
- **选择**：插件自管，冷却中直接 `setCancelled(true)`。Bukkit 取消该事件时**物品不消耗**，
  于是「不扣东西」不需要额外代码，也不会出现「先扣后判」的中间态。
- **代价**：冷却状态是内存态，重启/重连清零（`onQuit` 显式清，避免下线喝药上线免伤）。
- **不选 `USE_COOLDOWN` 的原因**：它的冷却分组是原版共享的，写进去会让本插件药水
  与原版食物/药水互相卡冷却，玩家体验变怪且难以解释。
- **推翻条件**：需要跨重启保持冷却时，改为 PDC + 时间戳落盘（注意与原版分组彻底隔离）。

---

## 15. 文档维护约定

四个文档职责不重叠，改完代码请对照下表决定更新哪一份：

| 文档 | 面向 | 写什么 | 不写什么 |
|---|---|---|---|
| [README.md](README.md) | 玩家/服主 | 玩法、安装、命令、权限、FAQ | 任何 API 名、包名、测试细节 |
| [ADVANCED.md](ADVANCED.md) | 进阶服主/插件作者 | 完整配置表、结算语义、API/事件、排错 | 内部实现细节、踩坑过程 |
| **DEVELOPMENT.md**（本文） | 维护者 | 包结构、链路、测试、构建、**踩坑**、ADR | 面向玩家的玩法介绍 |
| [PLATFORMS.md](PLATFORMS.md) | 维护者（跨分支验证时） | 跨服务端冒烟流程、各分支期望值、排查清单 | 通用开发约定（回本文） |
| [CHANGELOG.md](CHANGELOG.md) | 所有人 | 每版的 Added/Changed/Fixed + **升级注意** | 设计意图、实现细节 |
| [plan.md](plan.md) | 设计者 | 原始规格与需求 | 实现现状（会过时） |
| [ACCEPTANCE.md](ACCEPTANCE.md) | 验收者 | 实机证据、裁决结论 | 设计意图 |

> **PLATFORMS.md 为什么单独成文**：跨分支验证是一套**可重复的操作流程**（备 jar →
> 起服 → 读 RCON → 判读三类结局），与本文「怎么改代码」的关注点不同；
> 且它同时服务排查（服主报「我在 X 分支上装不上」）与新增支持声明两种场景。
> 踩坑**原因**仍记在本文 §10.8，那边只记**怎么跑、看什么**。

> **发版时别忘了 CHANGELOG**：`CHANGELOG.md` 是唯一记录「这版玩家会感觉到什么变化」的地方，
> 面向玩家的破坏性变更**必须**写进对应版本的「升级注意」，而不是只写在本文的踩坑表里。

**硬性要求**

1. 改了数值口径 → 同步 §3、ADVANCED §6、`SurvivalBudgetRegressionTest`，**三处必须一致**。
2. 新增踩坑 → 进 §10，写清「现象 / 根因 / 正确做法」，别只写结论。
3. 新增回归测试 → 注释里写明**钉的是哪个 bug**，否则下一个人会删掉它。
   **并且做一次反向验证**（把修复改回去确认测试变红）——不做这一步的回归测试有一半是装饰品（见 §10.5 ①）。
4. 改了 CI 行为 → 同步 §10.2 与本表。
5. **注释即需求**：凡是注释里写了「零累积 / 不消耗 / 退回原版 / 已清理」这类承诺，
   必须能在下一行代码里找到对应语句。写不出来的就从注释里删掉，别让它变成谎言（见 §10.5 ③）。
   > （已清理：`core/RadiationTask` 类注释曾写「减免 ≥ 1.0 完全免疫短路」，该分支在 v1.2 删除；
   > v1.3.2 文档轮次已把注释改写为「**不存在**『减免 ≥ 1.0 → 完全免疫』的短路分支」，
   > 与 §3 及 `RoundResult.IMMUNE` 的 javadoc 一致。此处留记录以免后来者反复「发现」同一问题。）
6. **批量文本替换后要抽查**：全局换数字（测试条数、版本号）极易误伤端口/坐标/版本串，
   替换后 `grep` 一遍形似端口或坐标的结果（见 §10.5 ⑤）。
7. **改缓存/判定逻辑 → 同步 §3.1 与 §10.6**，并在测试里覆盖「同一位置、参数变化」的维度
   （v1.3 的教训：固定参数的测试套件查不出键维度错误）。
8. **文档里的测试条数以 `mvn` 实际输出（Surefire 汇总）为准**：当前主工程 408 条、更新器 41 条。
   发布检查单、ADVANCED §2.3 与 ACCEPTANCE 对应小节——历史上这里就漂移过（265 vs 267）。
9. **★ 写「已验证」时必须写明验证层级**（v1.4 新增）。同一个词在不同层级含义完全不同：

   | 写法 | 含义 |
   |---|---|
   | 「单元测试覆盖」 | 只证明判定函数返回值正确 |
   | 「集成测试通过」 | 证明在 **Paper 语义**的 MockBukkit 上路径可达 |
   | 「已实测（版本号）」 | 在真实该分支上跑过，**可写「已验证」** |
   | 「未实测」 | 靠推理或隔离手法，**不要**写成「已验证」 |

   v1.4 曾把 `ServerBrand` 的 Folia 分支写成「已验证」，实际它在 Folia 上是死代码
   （§10.8.1）。因此支持矩阵类表述（ADVANCED §12.1、ACCEPTANCE §M）**必须逐分支标注**
   是否真机跑过，并带上版本号——「Leaf 1.21.11-179 已实测可加载」和「Leaf 理论可用」
   是两句完全不同的话。
10. **改了支持矩阵 → 三处同步**：`core/ServerBrand` 的枚举 / ADVANCED §12.1 表格 /
    ACCEPTANCE §M。新增分支支持声明前，先跑 `test-servers/run-smoke.ps1`。

> ⚠️ **统计口径的两个陷阱**（都实际踩过）：
> 1. **JDK 版本**：必须用 **JDK 21**。本机默认 JDK 若是 25，`mockbukkit/` 的 127 条用例会
>    全体报 `NullPointerException: No jar file selected`（见 §12），此时「全绿」是假象、
>    「全红」也不是代码问题。
> 2. **`@Nested` 的记账方式**：Surefire 把外层类记成 `Tests run: 0`，真正的条数在各
>    `OuterClass$NestedClass.txt` 里（例如 `BugHuntRegressionTest` 自身 0 条，6 个内层共 9 条）。
>    因此**不要**用「找 `Tests run: 0` 的类」判断测试丢失，要看总和。

> **文档里的相对链接请检查锚点**：GitHub 把标题转锚点时**会去掉点号**，
> `### 3.2 armor — 盔甲减免` → `#32-armor-盔甲减免`（不是 `#3-2-...`）。改标题后旧链接会失效。
