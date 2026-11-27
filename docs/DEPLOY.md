# 考场播音系统 · 交付清单（Java 后端 + Web 界面 v1）

## 交付物

| 文件                                               | 说明                            |
| ------------------------------------------------ | ----------------------------- |
| `target/exam-broadcast-0.1.0-SNAPSHOT.jar`       | 主机程序，含全部依赖与前端页面               |
| `target/exam-broadcast-0.1.0-SNAPSHOT-agent.jar` | 考场终端 agent 程序（每台考场机一份）        |
| `start.bat`                                      | 主机启动脚本（含自动自检）                 |
| `start-agent.bat`                                | 考场终端启动脚本                      |
| `data/media/`                                    | **已审核的 WAV 素材包（必须单独交付，不能留空）** |
| `docs/DEPLOY.md`                                 | 本清单                           |

前端已打包进 jar 的 `static/` 目录（HTML/CSS/原生 JS），**不需要单独部署，不需要 npm，不需要联网**。源码在 `src/main/resources/static/`。

## 运行环境

- Windows 10/11，JDK 24 或以上（主机和终端都要）
- 浏览器：Chrome / Edge（本机验证用 Edge）
- 不需要单独装数据库（SQLite 嵌入式）
- 不需要联网

## 启动

双击 `start.bat`：它会在独立窗口启动服务（标题「考场播音服务」），主窗口自动跑一轮自检——等就绪、查数据库重建、查 8 个关键接口与静态页、查 SSE 事件流，逐项打印 `[通过]/[失败]` 和汇总。自检窗口看完可直接关，浏览器打开 `http://localhost:8080`。

停止：到「考场播音服务」窗口按 `Ctrl+C`。

> 自检只读，不删改任何数据；正式日程/素材不会被清空。空库首次启动门禁默认锁住（第③项无日程）属正常。

## 界面七屏

| 屏      | 用途                                     |
| ------ | -------------------------------------- |
| A 总览看板 | 状态灯、当前播音、即将触发、三个控制按钮、开机自检四项勾选、SSE 直播事件 |
| B 播放日程 | 日程列表、新建日程、待触发行、手动触发/跳过/重建              |
| C 科目集合 | 集合列表、T<0 / T=0 / T>0 时间轴、新增节点          |
| D 播音方案 | 集合概览，快捷"用它建日程"                         |
| E 音乐素材 | 登记、审核、试听（走 HTTP 流）、生成提示音               |
| F 运行日志 | 按 result 口径筛选（成功/失败/跳过/手动）、导出 CSV      |
| G 考场终端 | 各考场 agent 在线状态、待播指令、最近心跳与当前任务          |

页面支持 URL 定位：`http://localhost:8080/#B` 直接打开播放日程屏，刷新后保持当前屏。

## 多机部署（主机 + 考场终端）

系统默认**单机播放**（声音从主机声卡出）。要让多台考场机由主机统一下发播报，在每台考场机部署 agent：

**1. 主机侧**

- 用 `start.bat` 启动主机（同上）。
- 若主机不是用 `localhost` 访问（agent 在别的机器），在 `application.yml` 配 `exam.agent.base-url`，或用启动参数指定 agent 能访问到的地址：
  ```
  java -jar exam-broadcast-0.1.0-SNAPSHOT.jar --exam.agent.base-url=http://192.168.1.10:8080
  ```
  这个地址只用于 agent 下载素材，不影响控制台访问。
- 放行 8080 端口的入站连接（Windows 防火墙）。

**2. 考场机侧**

- 拷贝两个文件到每台考场机：`exam-broadcast-0.1.0-SNAPSHOT-agent.jar` 和 `start-agent.bat`，放同一目录。
- 编辑 `start-agent.bat`，把 `HOST` 改为主机地址、`MACHINE` 改为本机唯一编号（如 `A01`/`B02`）、`ROOM` 改为考场名。
- 双击 `start-agent.bat` 启动；窗口会打印上线日志。G 屏「考场终端」看到该机 `● 在线` 即接入成功。
- 可把 `start-agent.bat` 放进「启动」文件夹实现开机自启。

**3. 配置节点播到哪台终端**

- C 屏新增节点时，「播放终端」下拉选对应机器；留空=主机本机播放。
- 建日程后，该节点到点会下发到指定终端，终端下载素材、本地声卡播放、播完自动回执；G 屏能看到待播指令数，A 屏事件流和 F 屏日志照常记录结果。

**回执闭环**：agent 调 `/api/states/{id}/report` 写回结果；某台机器断网或播失败，主机能看到 failed 日志，不会无声却记成功。agent 心跳 30 秒超时自动置离线；指令 300 秒未回执由调度兜底恢复。素材按 `state_id` 缓存在 `agent-cache/`，断网重播已下载素材不依赖主机。

## 考试当天操作顺序（不能跳步）

1. **核对系统时间**——A 屏「① 核对系统时间」显示当前时间，人工与标准钟核对后勾选。
2. **逐条试听素材**——E 屏逐个点「试听」，确认内容与音量后勾选「② 逐条试听素材」。
3. **确认今日日程**——B 屏检查开考时间和时间轴，勾选「③ 确认今日日程」。
4. **确认直播播报模式**——`late_seconds` 应为默认 120、`drill_mode=0`，勾选「④ 确认直播播报模式」。
5. 四项全勾后，红色「调度已锁定」提示条消失，顶部状态变为「自检通过」，调度进入待命。**未全勾时调度始终锁住，任何节点都不会播。**

> 若任一项自动检查 `auto_ok=false`，即使勾选也不会解除门禁——先把数据/素材修对。自动检查看的是：素材是否审核且文件存在、是否有未过期日程、是否符合直播播报要求。

> 手动触发节点后必须回执：点「手动触发选中节点」→ 确认实际播放结果 → 点「回执成功」或「回执失败」。后端直连播放（`exam.audio.enabled=true`）时会自动回执，手动回执会被挡住且不会覆盖历史。

## 六个 P0 修复点（已在代码中）

1. 应急广播播完后优先级归零，后续节点不再哑火
2. 原子占位 + 进程单例锁，双实例不会重复播
3. 失败靠 `reportResult` 回执才落库，不再恒记 success
4. `pause/resume` 真正控制调度，暂停期间节点保持 pending
5. 缺素材直接 failed + 告警，不会无声却全绿
6. 唯一键 `(schedule_id, node_id)` + 素材快照，同秒节点不丢、改素材不影响待播内容

## 淡入淡出（fade_sec）

C 屏新增节点可填 `fade_sec`（秒），播放时首尾自动做线性淡化，防爆音。实现在 `AudioEngine.prepare()`：

- 只处理 16-bit PCM WAV；其他格式自动降级用原文件，**不会因此播不出来**
- 淡化结果缓存在系统临时目录 `ringing-audio-cache/`，同参数复用，不污染项目 `data/`
- 音量仍由 `MASTER_GAIN` 控制；设备不支持时保持默认满音量继续播
- `fade_sec=0` 直接用原文件；fade 超过音频总时长时限制到半程，保证中间一段是原音量
- 演练提示音本身已带 50ms 淡化，再填 `fade_sec` 会叠加（更柔，不会出问题）

## 关键接口（前端与联调都走这套）

```
GET  /api/system/status              运行状态
GET  /api/preflight                  自检四项
POST /api/preflight/ack              {"key":"time","acknowledged":true}
POST /api/preflight/reset            重新锁定
GET  /api/schedules/{id}/states      待触发行
POST /api/states/{id}/fire           手动触发（只发 play）
POST /api/states/{id}/report         回执 ★ 必须调用，否则节点卡住
POST /api/system/emergency           {"wav_path":"..."}
GET  /api/system/events?since=N      轮询事件（联调/排错用）
GET  /api/system/events/stream        SSE 直播流（?since=N；重连自动带 Last-Event-ID）
GET  /api/logs?days=7&status=all     日志（按 result 口径）
GET  /api/media/{id}/stream          素材试听（支持 Range，浏览器 audio 直接用）
POST /api/media/generate-beep        {"name":"提示音","seconds":1}  生成并登记未审核素材
GET  /api/agents                     考场终端列表（在线状态/待播/心跳）
POST /api/agents/register            {"machine_id":"A01","name":"1号机","room":"第1考场"}
POST /api/agents/{id}/poll           {}  心跳+拉指令，agent 主循环调用
POST /api/agents/{id}/offline        终端主动下线
```

## 交付前检查

- [ ] `data/broadcast.db` 已删除（里面是演练数据，不能当正式配置发出去）
- [ ] `data/media/` 里是已审核的正式 WAV，不是演练提示音（含 `beep-*.wav` 的一律清掉）
- [ ] `exam.preflight.required: true`（application.yml）
- [ ] 全量测试通过：`mvn test`
- [ ] 用 jar 实跑过 `tools/HttpDrill.java`（联调脚本）
- [ ] 浏览器打开七屏确认无空白：`#A` ~ `#G`
- [ ] 多机场景：至少一台考场机跑过 `start-agent.bat`，G 屏显示在线，且一条远程节点实播并回执 success

## 已知事项

- Java 24 启动时有 4 行 `WARNING: A restricted method...`，来自 sqlite-jdbc 原生库加载，**不影响运行**。未来 Java 版本若要消除，给 JVM 加 `--enable-native-access=ALL-UNNAMED`。
- 淡入淡出仅对 16-bit PCM WAV 生效；其他格式自动用原文件，不影响播放。
- 事件中心是内存队列（300 条），服务重启后清空；界面走 SSE 实时推送，断线由浏览器自动重连并按 seq 续传，原 2 秒轮询接口保留供联调。
- D 屏「播音方案」是配置视图：当前版本没有独立的方案表，一个科目集合即一套时间轴，建日程时选定集合完成应用。

## 交付预演记录（2026-11-25）

从全新空库用交付 jar 实跑，按本文档「考试当天操作顺序」逐步核对，**11/11 项通过**：

- jar 启动 1 秒就绪，日志 0 ERROR；门禁默认锁住（`running=true / paused=true / ready=false`），无日程时第③项自动检查拦住
- 素材经 HTTP 流试听 200、`audio/wav`；时间轴生成 3 条（开考前 5 秒 / 开考 / 开考后 5 秒），中间节点 `fade_sec=0.3`
- 四项全勾后 `ready=true / paused=false`；3/3 节点回执 success
- 事件流 `started → paused → resumed → (play → audio_start → success → audio_end) ×3`；按 result 口径查到 3 条成功日志
- 六屏 Edge 无头截图 6/6 正常；全量测试 **28/28** 通过

预演中发现并修复：`GET /api/settings/late-seconds` 在空库时因 `Map.of(null)` 抛 NPE 返回 500，已加默认值 120 兜底并补回归测试。预演数据已清空，交付包为干净状态。

## SSE 直播播报改造验证（2026-11-25）

在交付版基础上把事件通道从 2 秒轮询升级为 SSE 实时推送，门禁第④项改为「确认直播播报模式」：

- **后端**：`EventHub` 增加订阅分发（单线程异步，不阻塞调度节拍线程）；新增 `SseHub` 管理连接（历史补发、缓冲无缝衔接、15 秒心跳、断线清理）；`GET /api/system/events/stream` 支持 `?since=N` 起点与 `Last-Event-ID` 断点续传。原 `/api/system/events` 轮询接口保留供联调。
- **前端**：`EventSource` 替换事件轮询，A 屏显示 LIVE 连接徽章，断线自动重连；播放生命周期事件触发状态联动刷新（350ms 防抖），按 `seq` 去重防重叠。
- **实跑验证**：SSE 流先补发 `started/paused` 历史事件，再实时推送 `resumed/paused`，序号连续无重复；带 `Last-Event-ID: 3` 重连只收到 id:4；门禁第④项显示「④ 确认直播播报模式」，详情含「符合直播播报要求」。
- **回归**：全量测试 **31/31** 通过（新增 `SseTest` 3 项），jar 已重新打包，前端 JS 语法检查通过。

## 多机部署（方案二：常驻 agent）验证（2026-11-25）

按「主机统一下发、考场机本地播放并回执」实现，新增 G 屏「考场终端」与独立 agent 程序。

- **数据层**：`agents`（注册/心跳/在线）、`agent_commands`（指令下发/原子领取/回执）两张表；`timeline_nodes` 与 `schedule_node_state` 增加 `machine_id`，节点可指定播到哪台终端（留空=主机本机播放）。
- **调度**：`Scheduler.tick()` 占位后按 `machine_id` 分流——有终端则 `enqueueCommand` 下发（不再本机播），无终端仍走本地 `AudioEngine`；回执统一走 `/api/states/{id}/report`，播放结果不因分发方式而失真。
- **agent 客户端**：`exam-broadcast-0.1.0-SNAPSHOT-agent.jar`（2.3MB，标准布局，只含 agent/AudioEngine + Jackson），长轮询拉指令 → HTTP 下载素材到 `agent-cache/`（按 `state_id` 缓存，断网可复用）→ 本机声卡播放 → 回执；`start-agent.bat` 双击启动，改 `HOST/MACHINE/ROOM` 三行即可部署。
- **实跑端到端**：主机空库启动 → 注册终端 A02（`online`）→ 建远程节点 → 全勾门禁 → 到点自动占位并下发 → agent 日志 `收到 1 条播报指令 → 播放 #1 → 回执成功` → 待播行 `result=success / 本机播放完成`、指令行 `done_at/result` 写入、事件流 `play → success`、G 屏 `pending_cmds=0`。
- **回归**：全量测试 **35/35** 通过（新增 `AgentApiTest.pollResponseShapeMatchesAgentClient` 锁定响应形状）。

### 本轮抓到并修复的三个问题

1. **agent jar 启动报 `ClassNotFoundException`**：maven-shade 插件声明在 spring-boot 插件之后，`package` 阶段先执行了 repackage，shade 拿到 BOOT-INF 布局的 fat jar，类被埋在 `BOOT-INF/classes/` 下，普通 `Main-Class` 的类加载器找不到。已把 shade 移到 spring-boot 之前，并用 `artifactSet` 只纳入 Jackson、用 `filters` 只保留 agent/AudioEngine 类 → agent jar 恢复标准布局，体积从 63MB 降到 2.3MB。
2. **agent 领到指令却不播放、不回执（静默丢指令）**：主机统一响应是 `{success,message,data:{commands:[...]}}`，`AgentMain.poll()` 却直读顶层 `resp.commands`，永远为 null 后静默 return。已改为解包 `data.commands`，并补 HTTP 回归测试断言指令不在顶层、且带 `command_id/state_id/media_url`。
3. **播放无超时保护**：部分声卡/驱动不触发 `LineListener.STOP`，`done.await()` 会永久卡死，该终端既不出声也不回执。已按 WAV 头估算时长 + 15 秒（clamp 15~180 秒）设超时，超时主动 `stop()` 并回执 failed，让主机能感知故障。

连带修复：`reportResult` 回执时同步把对应 `agent_commands` 标记 done（否则 G 屏「待处理指令数」虚高、陈旧指令占着 `state_id` 唯一键）；`Scheduler.recover()` 补上 `recoverStaleCommands`，与启动时的顺序一致。
