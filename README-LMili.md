# nightcore — LMili 适配版

上游：nulli0n/nightcore-spigot（commit d0d9b7e，2026-12-15，版本 2.17.2），
GPL-3.0，LICENSE 与署名保留原样。本目录是 LMili 适配副本，未推送。
它是 ExcellentCrates 等 NightExpress 插件的硬依赖，先适配它，下游插件
在 LMili 上才有统一调度可用。

## 改了什么

- 新增 `LMiliScheduler implements AdaptedScheduler`
  （`paper/.../bridge/paper/scheduler/`，上游没有 LMili 实现）：
  - `runTask` / `runTaskLater` / `runTaskTimer`：全局 tick 上下文，走
    LMili 的 GlobalRegionScheduler 兼容桥接，与 Folia 全局区域、
    Bukkit 主线程语义对齐（不用 `runAsync` 冒充全局任务）。
  - `runTask(Entity)` / `runTask(Location)` / `runTask(Chunk)`：走 LMili
    统一调度 `Mili.scheduler().forEntity/runAt`，在所属区域执行；
    实体已移除时按 `EntityOrphanedException` 静默跳过。
  - `runTaskAsync` / `runTaskLaterAsync` / `runTaskTimerAsync`：走统一
    调度异步设施。周期任务自重调度，异常记日志且链不断（finally
    重调度）；提交被拒（句柄已取消）时停链并告警，不留假活句柄。
  - `cancelTasks` 取消全局任务与全部已跟踪句柄。禁止自建线程。
- `PaperBridge.getScheduler` 平台探测改为 LMili → Folia → Paper
  （LMili 基于 Folia，必须先查）；LMili 类只经反射加载，非 LMili
  服务端不触碰 `fun.bm.mili.api` 类型。探测发生在插件 onEnable，
  此时 LMili 统一调度已初始化（loadPlugins 前）。
  Spigot 路径（`SpigotBridge`）不变，仍走 BukkitScheduler。
- `main/src/main/resources/lmili.json`：id `nightexpress.nightcore`、
  mainClass `su.nightexpress.nightcore.NightCore`（通用插件声明主类
  供 LMili 检查）、trust `LOCAL`。版本用 `${project.version}` 过滤。
- `plugin.yml` 加 `folia-supported: true` 与 `mili-supported: true`；
  `paper-plugin.yml` 加 `mili-supported: true`（原已有 folia-supported）。
- `paper/pom.xml` 加 provided 依赖 lmili-api 26.2-R0.3，运行时由
  LMili 服务端提供。

## 已知限制

- `NightCorePlugin` 里 `@Deprecated` 的 BukkitScheduler 兼容方法
  （`runTask(Consumer<BukkitTask>)` 等）未改：它们在 Folia/LMili 区域
  模型下本就不可用，下游应改用 `AdaptedScheduler`。本次不扩大改动面。
- 未做 LMili 实机运行验证；菜单/对话框/命令等内部调度都经
  `AdaptedScheduler`，理论上随本次适配走统一调度，待实机确认。

## 构建

JDK 21+ 与 Maven：`mvn -DskipTests package`（多模块：bridge/utils/
spigot/paper/main）。
验证记录（2026-12-26）：本机 Maven 拉依赖受限，改用 javac 验证。
bridge+paper 全部调度类（AdaptedScheduler/AdaptedTask/
DefaultBukkitScheduler/DefaultBukkitTask/FoliaScheduler/
FoliaScheduledTask/PaperScheduler/LMiliScheduler/LMiliScheduledTask）
对 paper-api 1.21.11 + lmili-api 26.2-R0.2 `--release 21 -Xlint:all`
编译通过（仅上游 DefaultBukkitScheduler 一条 deprecation 警告）。
整仓 Maven 构建与实机运行未验证。
