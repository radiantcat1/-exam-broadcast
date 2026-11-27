# 考场播音系统

一个考场播音系统，适用于中学机房的考试。

按时间轴自动播报的考场广播工具。配好「什么时间播什么」，考试当天启动，到点自动放音；支持暂停、跳过、手动补播、应急插播，播完自动记账。

单机由主机直接放音；多台考场机由主机统一调度——副机领指令、下载音频、本机出声、回执，全程只走 HTTP，副机不需要开放入站端口。

## 特性

- 七屏控制台：状态、日程、时间轴、集合、素材、日志、考场终端，浏览器打开即用
- 四项开机门禁，没勾齐任何节点都不会播
- SSE 实时事件流，播报生命周期看得见
- 多机拉模式，`machine_id` 隔离每台机器，30 秒心跳自动离线
- 内嵌 SQLite，不用装数据库；前端已打进 jar，不用 npm
- 音频淡入淡出，应急广播优先级最高且不改动待触发行

## 快速开始

### 环境

JDK 24 或以上（主机和副机都要），Windows 10/11，Chrome/Edge。不需要数据库、不需要联网、不需要 npm。

```bash
java -version
```

### 从源码构建

```bash
git clone https://github.com/radiantcat1/-exam-broadcast.git
cd Ringing
mvn clean package
```

产出两个 jar：

- `target/exam-broadcast-0.1.0-SNAPSHOT.jar` — 主机
- `target/exam-broadcast-0.1.0-SNAPSHOT-agent.jar` — 考场终端

启动主机：

```bash
java -jar target/exam-broadcast-0.1.0-SNAPSHOT.jar
```

浏览器打开 `http://localhost:8080`。

启动终端（同一台机器演示时）：

```bash
java -jar target/exam-broadcast-0.1.0-SNAPSHOT-agent.jar --host http://127.0.0.1:8080 --machine A01 --name A01 --room 第1考场
```

> 必须 `mvn clean package`。残留的 `target/classes` 会让已删除的页面还能访问。
> maven-shade 插件必须声明在 spring-boot 之前，否则 agent jar 会拿到 BOOT-INF 布局，报 `ClassNotFoundException: AgentMain`。

### 直接运行

下载 Releases 中的交付包，双击 `运行文件/主机/start.bat`，自检通过后浏览器打开 `http://localhost:8080`。

## 首次配置六步

顺序固定，少一步后面都会卡住：

1. **E 屏**登记素材，把 WAV 放到 `data/media/`，填绝对路径；也可点「生成提示音」快速试
2. **E 屏**逐条试听并审核 —— 不审核，门禁第②项永远过不去
3. **C 屏**新建集合（一个集合 = 一套时间轴 = 一个科目）
4. **C 屏**加节点：偏移秒数（`-300` = 考前 5 分钟）、名称、素材、音量、淡化、播放终端
5. **B 屏**新建日程：名称、集合、日期、开考时间（精确到秒）
6. **B 屏**选中日程 → 重建待触发行 —— 这步不做，到点什么都不会播

## 多机部署

主机侧必须把 `exam.agent.base-url` 设为副机能访问到的真实 IP，不能留 `localhost`：

```bash
java -jar exam-broadcast-0.1.0-SNAPSHOT.jar --exam.agent.base-url=http://192.168.1.10:8080
```

Windows 防火墙放行 8080 入站。

副机侧把整个「考场终端」文件夹拷过去，用记事本打开 `start-agent.ps1`，只改顶部三行：

```powershell
$HOST_URL = "http://192.168.1.10:8080"
$MACHINE  = "A01"
$ROOM     = "第1考场"
```

`MACHINE` 每台必须唯一，重名会互相抢指令。双击 `start-agent.bat`（不是 ps1），脚本会自动找 PATH、JAVA_HOME 和常见安装目录中的 JDK 24+。窗口保持打开即为在线。

## 控制原理

主机不直接碰副机的声卡，它把指令写进数据库队列，副机自己来领：

```
主机（到点）        数据库            副机（agent）
   |                  |                    |
   |-- 写指令 ------->|                    |
   |                  |<-- 轮询：有我的活吗 -
   |                  |--- 给你这条 ------>|
   |                  |                    |-- HTTP 下载音频
   |<--------- 播完回执 --------------------|-- 本机声卡播放
```

三张表撑起整条链路：`timeline_nodes.machine_id` 决定归谁播，`agents` 是在线台账，`agent_commands` 是指令队列（`state_id` 唯一防重复下发）。

细节见 [多机控制原理](docs/多机控制原理.md)。

## 项目结构

```
src/main/java/com/ringing/exam/
├── agent/AgentMain.java            副机主程序
├── core/AudioEngine.java           播放、淡入淡出
├── core/Clock.java                 考试时钟
├── core/Scheduler.java             调度、本地/远程分流
├── db/Db.java                      建库建表
├── db/ScheduleDao.java             数据操作、指令队列
├── preflight/PreflightService.java 四项门禁
├── web/AgentController.java        终端接口
├── web/MediaController.java        素材与 HTTP 流
├── web/SseHub.java                 SSE 事件流
└── web/SystemController.java       状态与事件接口
src/main/resources/
├── schema.sql                      十张表
├── application.yml                 配置
└── static/                         前端七屏
```

## 配置

```yaml
server:
  port: 8080
exam:
  db:
    path: data/broadcast.db
  agent:
    base-url: http://localhost:8080   # 多机时必须改成主机真实 IP
  audio:
    enabled: true                     # false = 走界面手动回执
  preflight:
    required: true                    # 门禁硬锁
```

数据库路径相对于**启动时的目录**，不是 jar 所在目录。`start.bat` 里有 `cd /d "%~dp0"`，所以双击时数据一定在 bat 旁边。用命令行在别的目录启动 `java -jar D:\...\x.jar` 时，数据会建在那个目录里。

## 已知限制

- 界面只能新建，不能删除或编辑日程、集合、节点（后端没有对应接口）
- 没有数据库迁移，改表结构后旧库不能用，只能删库重建；改代码前先备份 `data/`
- 同一时刻多条节点按 `sort_order` 决定先后，但同一时刻多条的执行顺序仍依赖认领 SQL

## 文档

- [完整使用说明](docs/交付说明.md) — 配置、考试当天操作、多机部署、常见问题、速查
- [多机控制原理](docs/多机控制原理.md) — 指令队列、心跳、超时、隔离机制、实测记录

## 许可证

MIT。
