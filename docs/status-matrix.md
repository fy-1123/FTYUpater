# 状态表（status-matrix）

> 目的：回答两个问题——**这个功能现在能不能用、在什么前提下能用**；**这个 gradle 任务要不要重跑**。
> 规则：每次跑完 gradle、每完成一个功能，立刻更新本表。不要靠记忆，也不要反复跑重任务。
> 最后更新：2026-11-06（v1 链路已物理删除；进服检查界面按原版控件重写并自适应窗口）

图例：✅ 已验证可用 ｜ ⚠️ 可用但有已知缺陷 ｜ 🚧 开发中 ｜ 📋 未开始 ｜ 🗑️ 已废弃/待重写

## A. 功能状态表

### A.1 v1 旧功能（2026-11-06 已全部移除）

v1 的 11 项功能（`/manifest` 平铺清单、`SyncManager` 文件名启发式比对、主菜单「FTYUpater 同步」按钮、
`PreJoinGuard` 缓存拦截、`SyncNetwork` 入服后询问源等）在 2026-11-06 整条删除，
源码移入 `.trash-v1-20261106/`（可恢复）。**不要按旧文档去找这些类**。删除范围与理由见 `docs/decisions.md` ADR-018。

| 原 ID | 原功能 | 现状 |
| --- | --- | --- |
| V1-01 | `/manifest`、`/file/<name>` HTTP | 🗑️ 已删除（由 `/api/v1/*` 取代） |
| V1-02 | 平铺清单（mods + `ftyupater/` 目录） | 🗑️ 已删除（由 ContentScanner + 代际取代） |
| V1-03 | 客户端下载到 `mods/` | 🗑️ 已删除（由 SyncEngine 取代） |
| V1-04 | 忽略列表仍被识别 | 🗑️ 已删除（改为 state.json 的 path 维度 opt-out/ignore） |
| V1-05 | 镜像删除无回收站 | 🗑️ 已删除（改为 trash/） |
| V1-06 | 进服前缓存拦截 | 🗑️ 已删除（由 JoinProbe + JoinDecision 取代） |
| V1-07 | 入服后询问同步源 | 🗑️ 已删除（由 status ping 广告取代） |
| V1-08 | `ftyupater-last-server.txt` | 🗑️ 已删除（由 `servers.json` 取代） |
| V1-09 | `ftyupater-pending-deletions.txt` | 🗑️ 已删除（由 `pending/pending.json` 取代） |
| V1-10 | 服务端配置热重载 | 🗑️ 已删除（改配置需重启） |
| V1-11 | 客户端配置自动写回 | 🗑️ 已删除（`syncUrl` 现在只由玩家/服务器广告提供） |

### A.2 v2 目标功能（按里程碑）

| ID | 功能 | 状态 | 所属里程碑 |
| --- | --- | --- | --- |
| V2-01 | 核心库：清单模型/哈希/路径校验/黑名单/比对引擎 | ✅ | M1（53 测试；`core/` 纯 JVM） |
| V2-02 | 服务端：扫描 + 内容寻址存储 + 代际 journal | ✅ | M2（ContentScanner/ContentStore/GenerationJournal/PackPublisher；runServer 实测） |
| V2-03 | 服务端：`/api/v1/*` HTTP API | ✅ | M2（health/pack/generations/files；curl 全通过） |
| V2-04 | 服务端：ping 广告同步地址 | ✅ | M4（`registerDisplayTest` 的 suppliedVersion 携带 `v2|<baseUrl>`；raw ping + decode 实测 `ftyupater="v2\|http://192.168.0.250:8081"`） |
| V2-05 | 客户端：下载/校验/暂存/应用/备份/回收站 | ✅ | M3（25 单测）+ M4 `LiveSyncIT` 对真实 dev 服务器跑通真实下载/应用/备份/回收站/state/log |
| V2-06 | 客户端：进服前探测 + 中文检查界面 + 一键同步 | ✅ 逻辑 / ⚠️ 外观 | **2026-11-06 重写**：界面改为原版 `ObjectSelectionList` + 全按窗口现算的布局（`MARGIN=8`/`BUTTON_H=20`/`ROW_H=24`，按钮贴底、列表吃中间剩余空间），任何窗口尺寸不重叠；差异列表按 必需安装/更新/手工禁用/待重启/多余清理/可选安装/已选择不要 排序并标色；点击路径行为原版控件。**主菜单入口已移除**，同步只在进服时发生。链路逻辑已由 `SyncScenarioTest` 13 项端到端覆盖；**界面在真机上的观感未确认**（用户要求不上真机测试） |
| V2-07 | 客户端：可选模组 opt-out（不计入差异） | ✅ | 比对/引擎层早支持（M1+M3 测试）；**2026-11-06 补上玩家 UI**：可选行右侧自绘 56×14 小按钮「我不要 / 恢复」，点击写 `state.json` 的 optOut 并立即重算差异刷新列表；required 行不显示该按钮（DiffEngine 对 required 无视 opt-out）。**2026-12-17 扩展到多余清理**：`SyncAction.Action.KEEP_LOCAL` 让清单外文件也能「我不要」，见 V2-16 |
| V2-08 | 版本管理：自动跟新 + 回退上一代 | ✅ 逻辑 / ⚠️ 点击流程 | **M5（2026-11-08）**：`LocalState.previousGeneration` + `advanceGeneration` 记住上一代；`RollbackPlanner` 合并本地备份与服务器历史（「刚退下来的」排第一）；`RollbackService` 两条路径（服务器代际清单重新同步 = 准，本地备份还原 = 离线兜底且标「可能不完整」）；`RollbackDetect` 检测服务器回退并在检查界面明说。单测 33 项（Planner 13 / Service 9 / Detect 11）。UI 见 V2-08b |
| V2-08b | 回退界面（`gui/RollbackScreen`） | ✅ 逻辑 / ⚠️ 点击流程 | 列表复用 `CheckLayout` 与 `ObjectSelectionList`；每行标来源（本地/服务器/两者）与文件数；按钮文案在只有本地备份时带「（本地备份）」。入口：进服前检查界面【版本回退】。**真机点击未验证**（用户要求不上真机） |
| V2-09 | ApplyHelper：退出后应用锁定文件变更 | ✅ 逻辑 | **M5（2026-11-08）**：`helper/ApplyHelper` 独立 JVM（`java -cp <jar> com.ftysync.helper.ApplyHelper <gameDir> <pid>`），`ProcessHandle` 轮询父进程退出（500ms，上限 10 分钟）后应用 pending；`MiniJson` 自带极简解析器（helper 不能假设 Gson 在）；结果写 `pending/helper-result.jsonl`，客户端 `ClientStartup` 下次启动弹 Toast 并收走。单测 36 项（MiniJson 17 / PendingApplier 19） |
| V2-10 | 回收站恢复 UI | ✅ 逻辑 / ⚠️ 点击流程 | **M6（2026-11-08）**：`TrashBrowser` 列时间戳目录 / 递归列文件 / 非破坏性还原（目标已存在则跳过，绝不覆盖）/ `pruneEmpty` 清空目录；`gui/TrashScreen` 界面，入口在回退界面的【回收站】按钮。还原用 `move` 而非 `copy`，文件离开回收站后目录才会变空。单测 13 项 |
| V2-11 | v1 配置/状态迁移 | ✅ 逻辑 | **M6（2026-11-08）**：`V1Migration` 读 `config/ftyupater-ignore.txt`（忽略列表）、`ftyupater-pending-deletions.txt`（待删）、`ftyupater-last-server.txt`（`host=url` 服务器记忆）；读完改名为 `*.migrated` 留证（不删）；按 `mods/` 真实大小写匹配；拒绝路径穿越。`ClientStartup` 首次 tick 调用并三路合并进 `state.json`/`pending.json`/`servers.json`。单测 10 项 |
| V2-12 | 单元测试套件（`core`/`server`/`client`/`client.gui`/`helper` 纯 JVM） | ✅ | 持续维护；当前 **384 个测试方法**（383 通过 + 1 skip），42 个 XML，见 §G 同步场景覆盖表；界面布局由 `CheckLayoutTest` 5 项在数学层面保证不重叠 |
| V2-13 | 小文件同步性能（并发 + 哈希缓存） | ✅ | **2026-11-13**：`SyncEngine.CONCURRENCY` 4→**16**（实测用户服务器并发 4 = 36 文件/秒，16 = 132 文件/秒即 3.7 倍，32 = 143 已饱和，取 16 是拐点）；新增 `core/HashCache`（mtime+size 命中就复用 sha256），服务端 `ContentScanner` 与客户端 `LocalScanner`/`JoinCheckScreen`/`RollbackScreen` 全部接入。用户服务器 1.9 GB / 25,022 文件原来每 10 秒全量重算哈希（一轮 40 秒追不上间隔），现在重扫接近零成本。单测 14 项 |
| V2-14 | 自举：模组版本不一致时先换模组再同步 | ✅ 逻辑 | **2026-11-13**：服务端 `ModArtifact` + `HttpSyncServer.setModArtifact` + `GET /api/v1/mod`（`ServerSyncRuntime.registerModArtifact` 把自己的 jar 放进对象存储）；客户端 `ModBootstrap`（拉 `/api/v1/mod` → `compareVersions` 比版本 → 不一致就下载校验后登记 `REPLACE mods/<自己>` 到 pending，等 ApplyHelper 换）。`JoinCheckScreen` 改成「先对版本，再拉清单」。协议见 `docs/protocol.md` §2.0。单测 20 项 |
| V2-15 | 小文件打包（bundle） | ✅ 逻辑 | **2026-11-13**：`core/BundleFormat`（魔数 `FTYB1`，头 JSON 不存 offset、由 size 累加；内容确定 → 同字节同 SHA256）、`core/BundlePlan`（≤256 KB 进包、按 path 排序、8 MB 或 1000 成员切组、成员 <2 的组丢弃）、`core/BundleRef`；服务端 `PackPublisher.buildBundles` + `ContentStore.putBytes`；客户端 `SyncEngine.downloadBundles`/`unpackBundle`（拆包后再逐个校验 SHA256）。**三条退回保险**：`bundles` 为空 / 组数不符 / 成员数不符或下载失败 → 整轮退回逐文件下载。`PackManifest.SCHEMA` 保持 **2**，`bundles` 只是新增顶层字段，2.0.x 客户端忽略它照旧逐文件下载 → 同步完成后新模组落进 `mods/`，下次启动自动升级。单测 35 项（BundleFormat 13 / BundlePlan 12 / PackManifestBundle 10）+ 端到端 `BundleSyncTest` 11 项 |
| V2-16 | 多余清理也能「我不要」 | ✅ 逻辑 | **2026-12-17**：新增 `SyncAction.Action.KEEP_LOCAL`。`DiffEngine` 的镜像清理段从两分支改三分支（`protectedSet` → `KEEP`；`optedOut` → `KEEP_LOCAL`；否则 `DELETE`）。**KEEP_LOCAL 刻意不退化成 KEEP**：保留一条可见动作，界面才有行、玩家才能点「恢复」，否则一旦说了不要就再也找不回来。`DiffResult.isInSync()` 白名单加它，`blocksJoin()` 不放行 DELETE 但放行 KEEP_LOCAL（玩家明确说要留着，再拦进服等于把选择权收回去）。`ApplyService` 的 default 分支天然跳过它，不落盘。界面 `Row` 新增 `toggleable` 字段与 `defaultToggleable(kind, role)`，让 DELETE / KEEP_LOCAL 行也画「我不要 / 恢复」；`kindOf`/`rank` 同步。与可选模组共用同一个 `state.optOut` 集合——两处表达的是同一件事：「这个路径我要自己管」。单测 4 项（`DiffEngineTest`）+ 端到端 2 项（`SyncScenarioTest` 的保留与反悔） |

## B. gradle 任务表（避免反复重跑）

| 任务 | 命令 | 产物 | 什么时候需要重跑 | 最近验证 | 耗时 |
| --- | --- | --- | --- | --- | --- |
| 编译 | `.\gradlew.bat compileJava --offline` | `build/classes/java/main` | 改 Java 源码后 | **2026-12-17 12:15 SUCCESS**；仅 4 条 removal 警告（`ModLoadingContext.get()` ×3 + `FMLJavaModLoadingContext.get()` ×1） | ~40s~2m42s（含 MixinGradle APT + downloadMcpConfig） |
| 单元测试（全量） | `.\gradlew.bat test --offline` | `build/test-results/test` | 改 `core/`/`server/`/`client/`/`helper/`/测试后 | **2026-12-17 SUCCESS**：383 PASSED / 0 FAILED / 1 SKIPPED（`LiveSyncIT`，需 runServer 在跑）；共 **384** 个测试方法 / 42 个 XML（数字以 `build/test-results/test/*.xml` 求和为准，别看控制台摘要） | ~1m19s~5m31s（含 compileJava 全量） |
| 同步场景（新增） | `.\gradlew.bat test --offline --tests "com.ftysync.client.SyncScenarioTest"` | `build/test-results/test` | 改发布/比对/下载/清理任何环节后 | **2026-11-07 SUCCESS（41s）13/13 通过**；进程内真 `HttpSyncServer` + 临时游戏目录，不启动游戏 | ~41s |
| 单元测试（性能与自举） | `.\gradlew.bat test --offline --tests "com.ftysync.core.HashCacheTest" --tests "com.ftysync.client.ModBootstrapTest" --tests "com.ftysync.server.HttpSyncServerTest"` | `build/test-results/test` | 改哈希缓存 / 自举 / HTTP 路由后 | **2026-11-13 SUCCESS**：HashCache 14 + ModBootstrap 20 + HttpSyncServer 13 = 47 项全过 | ~1m30s |
| 单元测试（打包 bundle） | `.\gradlew.bat test --offline --tests "com.ftysync.core.BundleFormatTest" --tests "com.ftysync.core.BundlePlanTest" --tests "com.ftysync.core.PackManifestBundleTest" --tests "com.ftysync.client.BundleSyncTest"` | `build/test-results/test` | 改 bundle 格式 / 分组规则 / 拆包逻辑后 | **2026-11-13 SUCCESS**：BundleFormat 13 + BundlePlan 12 + PackManifestBundle 10 + BundleSync 11 = 46 项全过 | ~1m13s |
| 单元测试（仅客户端） | `.\gradlew.bat test --offline --tests "com.ftysync.client.*"` | `build/test-results/test` | 只改客户端代码时 | 本次未单跑；按 XML 分类求和为 **141 个方法**（含 `LiveSyncIT` 1 skip）；`gui.CheckLayoutTest` 5 项、`helper.*` 36 项可分别单独跑 | ~1m5s~2m30s |
| 单元测试（仅 helper） | `.\gradlew.bat test --offline --tests "com.ftysync.helper.*"` | `build/test-results/test` | 改 ApplyHelper / PendingApplier / MiniJson 后 | **2026-11-08 SUCCESS**：36 项全过（MiniJson 17 + PendingApplier 19） | ~2m |
| 单元测试（回退与回收站） | `.\gradlew.bat test --offline --tests "com.ftysync.client.Rollback*" --tests "com.ftysync.client.TrashBrowserTest" --tests "com.ftysync.client.V1MigrationTest"` | `build/test-results/test` | 改 M5/M6 逻辑后 | **2026-11-08 SUCCESS**：RollbackPlanner 13 + RollbackService 9 + RollbackDetect 11 + TrashBrowser 13 + V1Migration 10 = 56 项全过 | ~2m30s |
| 真实服务器集成（手工） | 先 `runServer`，再 `.\gradlew.bat test --offline --tests "com.ftysync.client.LiveSyncIT"` | 临时目录，无仓库污染 | 改下载/应用/备份/回收站/HTTP 后 | 2026-10-22 PASSED（真实下载 6 文件、清理多余 jar、备份旧文件、state/log、二次比对一致） | ~2m30s |
| 打包 | `.\gradlew.bat build --offline` | `build/libs/FTYUpater-2.1.3.jar`（reobf） | 交付/发布/需要最终 jar 时 | **2026-12-17 12:20 SUCCESS**；`addMixinsToJar` + `jar` + `reobfJar` 均执行，`jarJar`/`reobfJarJar` SKIPPED；jar **298,298 字节**，含 `BundleFormat`/`BundlePlan`/`BundleRef`、`HashCache`、`ModBootstrap`、`ModArtifact`、`Addresses`/`BindFailure`/`ReloadReport`/`ServerConfigSnapshot`、`FTYUpater$ConfigReloadListener`；jar 内 `META-INF/mods.toml` 的 `version="2.1.2"`（由 `gradle.properties` 的 `mod_version` 注入；`processResources` 已把 `mod_version` 声明成 `inputs.property`，否则改版本号后该任务仍 UP-TO-DATE、jar 内还是旧号） | ~1m31s（首次含 downloadMcpConfig 时更久） |
| 客户端运行 | `.\gradlew.bat runClient --offline --args="--quickPlayMultiplayer <host:port>"` | 启动游戏（`run/`） | 改 mixin/UI/客户端网络/进服流程后 | **暂停使用**：用户 2026-11-07 明确要求不上真机测试；界面外观因此仍是「未验证」 | 3~4 分钟（起服约 2.5 分钟） |
| 服务端运行 | `.\gradlew.bat runServer --offline` | 启动服务器（`run/`，需 EULA；v2 HTTP :8081） | 改服务端发布/HTTP/广告后 | **暂停使用**：同上；服务端行为改由进程内 `HttpSyncServer` 测试覆盖 | 2~3 分钟 |
| 数据生成 | `.\gradlew.bat runData` | `src/generated/resources` | 改数据生成时（当前项目未用） | 未跑 | 待测 |

**基线事实（2026-11-07，`build --offline`）**：

- 结果：BUILD SUCCESSFUL，1 分 58 秒（19:07）；
- 执行任务：`addMixinsToJar`、`jar`、`configureReobfTaskForReobfJar`、`reobfJar`、`assemble`、`build`；UP-TO-DATE：`compileJava`、`processResources`、`classes`、`test`、`check`；SKIPPED：`jarJar`、`reobfJarJar`；
- 注意：`build` 会触发 `downloadMcpConfig`，是耗时大头之一。**日常改代码不要跑 `build`**，用 `compileJava` / `test`。

## C. 构建产物状态

| 产物 | 路径 | 生成方式 | 状态 | 生成时间 |
| --- | --- | --- | --- | --- |
| v2 发布 jar | `build/libs/FTYUpater-2.1.3.jar`（298,298 字节） | `build`（reobfJar） | ✅ **当前交付产物**（含 `ftyupater.mixins.json`、`ftyupater.refmap.json`、`CheckLayout`、`JoinCheckScreen`、`helper/*`、`RollbackScreen`、`TrashScreen`、`HashCache`、`ModBootstrap`、`ModArtifact`、`BundleFormat`、`BundlePlan`、`BundleRef`、`Addresses`、`BindFailure`、`ReloadReport`、`ServerConfigSnapshot`、`FTYUpater$ConfigReloadListener`；`mods.toml` 内 `version="2.1.3"`） | 2026-12-17 12:20 |
| v1 旧 jar | `.trash-v1-20261106/FTYUpater-1.0.0.jar` | 旧 `build` | 🗑️ 已移出 `build/libs/`（可恢复） | 2026-09-13 |
| 开发 classes | `build/classes/java/main` | `compileJava` | ✅ | 2026-11-13 01:17 |
| Mixin refmap | `build/resources/main/ftyupater.refmap.json` | 注解处理器 | ✅（v2） | 随 build 生成 |

## D. 环境事实

| 项 | 值 |
| --- | --- |
| JDK（JAVA_HOME） | 21.0.12+7-LTS（Oracle），编译 release=17 |
| Gradle | wrapper 8.8；`org.gradle.daemon=false`、`-Xmx3G` |
| 离线构建 | ✅ 可行（依赖已缓存，`--offline` 成功） |
| ForgeGradle 环境检查 | ⚠️ 会在插件 apply 时联网 HEAD `maven.minecraftforge.net`/`libraries.minecraft.net`（无超时），网络不通时构建静默卡 2~5 分钟；已在 `gradle.properties` 用 `systemProp.net.minecraftforge.gradle.check.certs=false` 关闭 |
| run/ 开发环境 | `run/eula.txt`(true)、`run/server.properties`(端口 25599)、`run/mods/` 假 jar fixtures、`run/clientpack/`；服务端数据在 `run/ftyupater/server/` |
| Forge | 1.20.1-47.4.0，mappings official |
| dev mixin | MixinGradle 0.7.38 + `mixin { add sourceSets.main, "ftyupater.refmap.json" }` + runs `--mixin.config=ftyupater.mixins.json` + mixins.json `refmap`；dev 没有 manifest MixinConfigs 也能加载（ADR-016） |
| 桌面会话 | 2026-11-07 实测已解锁（`SessionId=1`、`UserInteractive=True`，截图可用）；但用户明确要求**不上真机测试**，所以不再用它做 GUI 验收 |
| 文本编辑 | ⚠️ 禁止用 PowerShell `Set-Content`/`Get-Content` 回写源码/文档（会加 BOM 导致 javac 失败，或按 ANSI 破坏中文，ADR-013）；一律用编辑工具/python（UTF-8 无 BOM） |
| 工作目录 | `C:\CodeSpace\Java\FTYUpater`（git 仓库，远程 <https://github.com/fy-1123/FTYUpater>，分支 `main`） |

## E. 维护规则

1. 跑完任何 gradle 任务 → 更新 B 表对应行（时间/结果/耗时）；产物变化 → 更新 C 表。
2. 功能可用性变化 → 更新 A 表（状态、前提、证据）。
3. 功能不可用必须写明**前提条件**（例如「需要服务器端口可达」「只在 Windows 出现」），不要只写「可用/不可用」。
4. 里程碑结束时，A 表中对应行改为 ✅ 或 ⚠️，并补充证据（测试名/命令/截图路径）。

## F. 里程碑记录

| 里程碑 | 日期 | 结果 | 证据 |
| --- | --- | --- | --- |
| M0 方案/文档/基线 | 2026-10-21 | ✅ | 文档齐全；`build --offline` 110 秒 |
| M1 core 纯逻辑库 | 2026-10-21 | ✅ | `test` 53 全绿（2m09s，含 4 次首轮失败修复） |
| M2 服务端发布 | 2026-10-21 | ✅ | `test` 81 全绿；`runServer` E2E 全通过（`/api/v1` 全路由、自动 rescan、保留 2 代、旧代回退、黑名单、自身排除） |
| M2 文档事故 | 2026-10-21 | ⚠️ 已恢复 | `status-matrix.md`/`dev-workflow.md` 被 PowerShell 回写破坏 UTF-8，已按 DSH 会话记录原文恢复；规矩见 ADR-013 |
| M3 客户端同步引擎 | 2026-10-21 | ✅ | `test` 106 全绿（M3 新增 25：下载/校验/重试/锁→pending/备份/回收站/磁盘预检） |
| M4 文档误报 | 2026-10-22 | ⚠️ 已更正 | 曾汇报「M4 已完成」但磁盘上文档/代码未同步；以磁盘为准重做 M4 真机验证后才在文档标记完成 |
| M4 进服检查 + 一键同步 | 2026-10-22 | ⚠️ 基本完成 | `test` **130 全绿**；服务端广告 decode 实测；客户端拦截/探测/清单/差异实测（servers.json）；`LiveSyncIT` 真实服务器同步通过；GUI 点击全流程待人工（锁屏） |
| M4 dev mixin 修复 | 2026-10-22 | ✅ | `ConnectScreenMixin` 在 dev 生效：MixinGradle + refmap + `--mixin.config`；`JoinBypass` 解决非 private 静态方法限制 |
| v1 链路删除 + 界面重写 | 2026-11-06 | ✅ 逻辑 / ⚠️ 外观 | 19 个 v1 类移入 `.trash-v1-20261106/`；`JoinCheckScreen` 改原版控件 + 自适应布局；`compileJava`/`test`/`build` 全绿；界面外观未在真机确认（用户要求不上真机） |
| 同步场景端到端测试 | 2026-11-07 | ✅ | 新增 `SyncScenarioTest` 13 项；全量 `test` **148 个方法 / 147 通过 / 1 skip**（23 个 XML） |
| 界面布局抽成 CheckLayout | 2026-11-07 | ✅ 逻辑 / ⚠️ 点击流程 | 纵向坐标全部移入 `client/gui/CheckLayout.java`（纯整数、零 MC 依赖）；新增 `CheckLayoutTest` 5 项，160~3840 宽 × 40~2160 高逐尺寸断言文字/列表/按钮三者不重叠；`build` 重新打包 147,746 字节，jar 内已含 `CheckLayout.class`（旧 jar 是 22:46 的陈旧产物，已覆盖）；**进服→一键同步→重启→进服 点击流程仍未验证**（用户要求不上真机） |
| M5 版本管理与回退 + ApplyHelper | 2026-11-08 | ✅ 逻辑 / ⚠️ 点击流程 | 新增 10 个类：`helper/{ApplyHelper,PendingApplier,HelperResult,MiniJson}`、`client/{HelperLauncher,PendingNotice,ClientStartup,RollbackPlanner,RollbackService,RollbackDetect,ServerGeneration}`、`gui/RollbackScreen`；改 `LocalState`（`previousGeneration` + `advanceGeneration`）、`SyncEngine`、`PackClient`（带 generation 重载 + `fetchGenerations`）、`FTYUpater`（DistExecutor 挂客户端启动检查）、`JoinCheckScreen`（回退检测 + 【版本回退】入口）。新增单测 **63 项**（MiniJson 17 / PendingApplier 19 / PendingNotice 11 / RollbackPlanner 13 / RollbackService 9 / RollbackDetect 11 —— 注：前两类的 36 项在 helper 包）。**所有点击流程未在真机验证** |
| M6 打磨与交付 | 2026-11-08 | ✅ 逻辑 / ⚠️ 点击流程 | `TrashBrowser`（回收站读取/非破坏性还原/清空目录）+ `gui/TrashScreen`（界面，入口在回退界面）+ `V1Migration`（v1 三件文本配置迁移，改名留证）+ `ClientStartup.migrateFromV1` 接线；新增 `docs/testing.md`（14 节 E2E 手工清单，全部未执行并如实标注）；单测 **23 项**（TrashBrowser 13 / V1Migration 10）。全量 `test` **251 个方法 / 250 通过 / 1 skip / 31 个 XML**；`build` 236,915 字节 |
| 端口占用提示 + 死键清理 | 2026-11-10 | ✅ | `ServerSyncRuntime.start()` 单独 catch `java.net.BindException`，日志写明「哪个地址:哪个端口被占用 + `netstat -ano \| findstr :<port>` 查占用者 + 改 `server.httpPort` + 或 `server.enabled=false`」，然后 `stop()` 干净退出（此前只吞成一句「启动失败」）；删除 `ModConfig.Server.syncFolder` 死键——声明后全项目零读取（扫描器只认 `mods/` 与 `clientpackFolder`），属 `clientpackFolder` 之前的残留设计。`test` **251 / 250 过 / 1 skip / 31 XML**（1m5s）；`build` **237,087 字节**（59s） |
| 模组版本号单一来源 + clientpack 语义 | 2026-11-10 | ✅ | `META-INF/mods.toml` 原写死 `version="1.0.0"`，而 jar 叫 `FTYUpater-2.0.0.jar`、`gradle.properties` 里 `mod_version=2.0.0` → `/api/v1/health` 回报 `modVersion:"1.0.0"`、模组列表也显示 1.0.0。改为 `version="${mod_version}"`，`build.gradle` 的 `processResources` 用 `filesMatching('META-INF/mods.toml'){ filter }` 做纯文本替换（**不用 `expand`**，否则 Forge 的 `${file.jarVersion}` 等占位符会被 Groovy 求值炸掉）。另核实并写清 `clientpackFolder` 语义：`ContentScanner.scanClientpack` 用 `clientpackDir.relativize(file)`，目录名本身不进客户端路径，配成 `ftyupater/mods` 会让文件落到客户端游戏根目录；配置注释改写 + `ServerSyncRuntime.warnIfClientpackLooksWrong` 对以 `mods`/`config`/`resourcepacks`/`shaderpacks` 结尾的目录名打启动警告。`build` **1m17s / 237,868 字节**，jar 内 `version="2.0.0"`；`test` 251/250/1/31 XML |
| 小文件同步性能（并发 + 哈希缓存） | 2026-11-13 | ✅ 逻辑 | 起因：用户要同步 TACZ 文件夹枪包，实测其服务器清单已有 **25,022 个文件 / 1.92 GB**（clientpack 24,905 个），按并发 4 光请求往返就 11.5 分钟、首次同步 16 分钟起步。实测并发曲线（120 个最小文件）：4 → 36 文件/秒、8 → 78、16 → **132**、32 → 143（饱和）；单文件顺序 89 ms/个。改动：`SyncEngine.CONCURRENCY` 4→16（3.7 倍）；新增 `core/HashCache`（mtime+size 命中即复用 sha256，脏数据逐条跳过不抛异常），接入 `ContentScanner`（服务端原来每 10 秒全量重算 1.9 GB 哈希，一轮 40 秒追不上 10 秒间隔）、`LocalScanner`、`JoinCheckScreen`、`RollbackScreen`。单测 **14 项**（HashCacheTest）。**未做**：小文件打包 bundle（收益更大但要改协议，用户选了 B+C） |
| 小文件打包 bundle（2.1.0） | 2026-11-13 | ✅ 逻辑 | 用户要求「做 A（小文件打包），但 2.0 的老客户端这次也要能正常工作，同步完成后新模组也发下去，下次就用新行为」。实现：`core/BundleFormat`（魔数 `FTYB1`，头 JSON 不存 offset 由 size 累加，格式内容确定 → 同成员同顺序同字节）、`core/BundlePlan`（≤256 KB 进包、按 path 排序、8 MB 或 1000 成员切组、<2 成员的组丢弃）、`core/BundleRef`；服务端 `PackPublisher.buildBundles` + `ContentStore.putBytes`（内存归档，不重算哈希）；客户端 `SyncEngine.downloadBundles`/`unpackBundle`（拆包后**再逐个校验 SHA256**）、`downloadTo` 超时放宽到 30s。**兼容做法**：`PackManifest.SCHEMA` 保持 **2**，`bundles` 只是新增顶层字段 → 2.0.x 客户端 Gson 忽略它、照旧逐文件下载，同步完成后新模组落进 `mods/`，下次启动自动升到 2.1.0。**三条退回保险**：`bundles` 为空 / 组数不符 / 成员数不符或下载失败 → 整轮退回逐文件下载（宁慢不错）。同时改 `ModBootstrap.Plan.maySyncFiles()` 由「版本不一致返回 false」改为**永远 true**——原实现会把玩家挡在门外，自举链反而断。单测 **46 项**（BundleFormat 13 / BundlePlan 12 / PackManifestBundle 10 / 端到端 BundleSyncTest 11）。全量 `test` **336 方法 / 335 过 / 1 skip / 37 XML**；`build` **1m31s / 275,325 字节**，jar 内 `version="2.1.0"` |
| 自举接口（版本不一致先换模组） | 2026-11-13 | ✅ 逻辑 | 用户要求「每次检查时若客户端与服务器同步模组版本不一致，先通过一个接口同步版本，再用新版本模组同步文件」。服务端：`server/ModArtifact`（version/sha256/size）+ `HttpSyncServer.setModArtifact` + `GET /api/v1/mod`（`available=false` 时只给 `reason` 不给 `download`）+ `ServerSyncRuntime.registerModArtifact` 把自己的 jar 放进对象存储。客户端：`client/ModBootstrap`（拉 `/api/v1/mod` → `compareVersions` → 不一致则下载校验后登记 `REPLACE mods/<自己的 jar 名>` 到 pending，交给 ApplyHelper 换，**不当场替换**）；`JoinCheckScreen` 改为「先对版本，再拉清单」。协议写进 `docs/protocol.md` §2.0 并声明字段只能加不能改。单测 **20 项**（ModBootstrapTest）+ HttpSyncServer 新增 4 项 |
| 配置热重载 + 地址健壮性（2.1.2） | 2026-12-16 | ✅ 逻辑 | 用户要求「添加配置手动热重载，修复一下有时候ipv6或者不存在的地址还是什么什么会导致崩溃」。**热重载**：`/ftyupater reload`（权限 2）+ `ModConfigEvent.Reloading`（MOD 总线，只处理 COMMON 的 `ftyupater-server.toml`）→ 同一入口 `ServerSyncRuntime.onServerConfigChanged()`；`core/ServerConfigSnapshot` 比对「当前运行时按哪份配置建的」，只有 `enabled`/`httpPort`/`bindAddress`/`clientpackFolder`/`advertiseSyncSource`/`publicSyncUrl` 变了才 `stop()+start()`，`blacklist`/`packId`/`retainGenerations` 留给下一次 publish（不值得为它们断服务）。`serverActive` 挡住客户端加载 COMMON 配置时误起 HTTP；`PUBLISHING` 为真时只记日志不打断发布。**地址**：`core/Addresses`（`stripBrackets`/`hostForUrl`/`baseUrl`/`normalizeBaseUrl`）成为唯一规整入口——`HttpSyncServer.start()` 先剥括号再 `new InetSocketAddress` 并对 `isUnresolved()` 抛 `UnknownHostException`；`httpUrl()`/`SyncAdvert` 全走它。分不清的裸 IPv6（`http://::1:8081` 既可能是「地址 `::1` 的 8081 端口」也可能是「地址 `::1:8081`」）**拒绝而非猜**。`core/BindFailure` 把监听失败分 `PORT_IN_USE`/`CANNOT_ASSIGN`/`UNRESOLVED`/`PERMISSION`/`OTHER`，各给对应修法；`start()` 的 catch 由 `BindException` 放宽到 `IOException\|RuntimeException`，记 `lastFailure` 给 `/ftyupater status` 显示。`SyncAdvert.setSource` 改返回 `boolean`（非法地址不再静默回退）+ `lastRejection()`；`detectLocalUrl` 优先 IPv4、退化到非链路本地 IPv6 并补方括号。`ConnectScreenMixin` 在 `address == null \|\| data == null` 时不拦截、构造界面用 `catch (Throwable)` 兜住且**先构造成功再 `ci.cancel()`**；`JoinProbe` 用 `ServerAddress.isValidAddress` 判畸形地址（`parseString` 对畸形串返回硬编码的 `server.invalid` 而不抛异常）；`JoinCheckScreen.continueToServer` 与 `RollbackScreen`/`TrashScreen` 的 `closeToParent` 补空值兜底。单测 **37 项**（Addresses 12 / BindFailure 9 / ReloadReport 8 / ServerConfigSnapshot 8）；全量 `test` **379 方法 / 378 过 / 1 skip / 42 XML**；`build` **297,946 字节**，jar 内 `version="2.1.2"` |

## G. 同步场景覆盖表（「什么情况下可用 / 不可用」）

全部由 `src/test/java/com/ftysync/client/SyncScenarioTest.java` 覆盖，纯 JVM（进程内 `HttpSyncServer` + 临时游戏目录），不启动 Minecraft。

| # | 场景 | 期望结果 | 覆盖测试 | 状态 |
| --- | --- | --- | --- | --- |
| 1 | 全新客户端，服务器有必需 + 客户端专属文件 | 缺必需 → 拦进服；同步后装齐；再比对一致 | `freshClientInstallsEverything` | ✅ |
| 2 | 客户端已与服务器一致 | 自动继续，不下载任何东西 | `inSyncClientAutoContinues` | ✅ |
| 3 | 服务器新增一个模组 | 只下载新的那一个，老文件不重写 | `serverAddsNewModOnlyNewOneInstalled` | ✅ |
| 4 | 服务器更新同一个模组 | 覆盖新内容，旧版本进 `backup/<gen>/` | `serverUpdatesModBacksUpOldVersion` | ✅ |
| 5 | 客户端 `mods/` 里有服务器没有的 jar | 自动清理进 `trash/<时间>/`，不直接删 | `extraClientJarGoesToTrash` | ✅ |
| 6 | 玩家对可选模组点了「我不要」 | 不下载、不报错、不算差异、不拦进服 | `optedOutOptionalIsSkippedAndDoesNotBlock` | ✅ |
| 6b | 玩家对多余 jar 点了「我不要」 | 留在原地、不进回收站、不算差异、不拦进服 | `optedOutExtraJarIsKeptInPlace` | ✅ |
| 6c | 说了「我不要」之后又点「恢复」 | 下一次同步照常清理进回收站 | `optedOutExtraJarCanBeUndone` | ✅ |
| 7 | 玩家手动把必需模组改成 `.disabled` | 识别为「手工禁用」，拦住进服 | `manualDisabledRequiredBlocksJoin` | ✅ |
| 8 | 服务器没装 FTYUpater | 什么都不提示，直接进服 | `serverWithoutModAutoContinues` | ✅ |
| 9 | 服务器装了模组但没配同步地址 | 提示一句，仍允许进服 | `serverWithModButNoSourceContinuesWithNotice` | ✅ |
| 10 | 同步服务连不上 / 拉清单失败 | 提示后仍可进服，不能把玩家关在门外 | `fetchFailureContinuesWithNotice` | ✅ |
| 11 | 同一份内容出现在两个路径 | 只下载一次，两处都装好 | `sameContentTwoPathsBothInstalled` | ✅ |
| 12 | 连续同步两次 | 第二次完全无动作（幂等） | `secondSyncIsNoOp` | ✅ |
| 13 | 服务器黑名单里的文件 | 清单里没有，客户端不会被要求下载 | `blacklistedFileIsNotPublished` | ✅ |

**未覆盖 / 需要真机才能验证的**（诚实标注，不要当已通过）：

| 场景 | 为什么现在测不了 |
| --- | --- |
| 进服检查界面的实际观感、不重叠 | 需要启动游戏看画面；用户要求不上真机 → 只有布局代码层面的保证 |
| 点「一键同步」按钮 → 进度 → 完成 | 同上，需要鼠标点击真界面 |
| 正在被 JVM 锁住的 `mods/*.jar` 替换 | 纯 JVM 测试里文件不被锁，永远走「立即应用」分支；锁 → pending 的分支由 `ApplyServiceTest.lockedReplaceGoesToPending` 用桩覆盖；真锁 + helper 补上的完整链路见 `docs/testing.md` 第 7 项 |
| `pending/pending.json` 在退出后自动应用 | 逻辑已由 `PendingApplierTest` 19 项覆盖（含 `runWritesResultAndClearsPending`、`lockedTargetStaysPending`）；**真进程等待与真锁未验证**，见 `docs/testing.md` 第 7/8 项 |
| 服务器广告经真实 Forge status ping 传回客户端 | 需要真服务器 + 真客户端；协议层由 `AdvertParserTest` / `JoinDecisionTest` 覆盖 |
| 版本回退的完整点击流程 | 逻辑已由 `RollbackPlannerTest` 13 / `RollbackServiceTest` 9 / `RollbackDetectTest` 11 覆盖；界面点击见 `docs/testing.md` 第 10 项 |
| 回收站还原的完整点击流程 | 逻辑已由 `TrashBrowserTest` 13 项覆盖；界面点击见 `docs/testing.md` 第 6 项 |
| v1 迁移在真机首次启动的行为 | 逻辑已由 `V1MigrationTest` 10 项覆盖；真机见 `docs/testing.md` 第 12 项 |

