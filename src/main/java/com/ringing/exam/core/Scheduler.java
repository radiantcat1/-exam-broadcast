package com.ringing.exam.core;

import com.ringing.exam.db.ScheduleDao;
import com.ringing.exam.db.ScheduleState;

import java.io.File;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;

/**
 * 调度引擎：每秒问一次「现在该播什么」，只回答调度，不碰界面。
 * ★ P0 收口：进程单例锁 / 原子占位 / 暂停真暂停 / 失败靠回执 / 缺素材 failed / 时间跳变告警。
 */
public class Scheduler {
    public static final long TICK_SECONDS = 1;
    public static final int LATE_SECONDS = 120;
    public static final int JUMP_THRESHOLD_SEC = 60;
    public static final int CLAIM_TIMEOUT_SEC = 300;

    /** 播放请求。返回 true=接受；真实结果由 done(playing=false, error) 回执。 */
    @FunctionalInterface
    public interface Player {
        boolean play(String wav, int volume, double fadeSec, String priority,
                     BiConsumer<Boolean, String> done);
    }

    /** 事件出口。kind: play/success/failed/skipped/manual/emergency/time_jump/started/stopped/paused/resumed */
    @FunctionalInterface
    public interface Listener {
        void on(String kind, Map<String, Object> payload);
    }

    private final ScheduleDao dao;
    private final Player player;
    private final Listener listener;
    private final Path lockPath;
    private final String owner;
    /** 主机对外地址，agent 用它下载素材；默认本机 8080。 */
    private String baseUrl = "http://localhost:8080";
    private final Set<Long> manualIds = new HashSet<>();
    private final AtomicBoolean stopFlag = new AtomicBoolean(true);

    private volatile boolean running = false;
    private Thread thread;
    private FileChannel lockChannel;
    private FileLock fileLock;
    private LocalDateTime lastNow;
    private long lastTickMs;

    /** 命令行/后端直连：把 AudioEngine 作为播放后端。传 null 则走界面回执路径。 */
    public Scheduler(ScheduleDao dao, AudioEngine audio, Listener listener) {
        this(dao, audio == null ? null : audio::play, listener, Path.of("data", ".instance.lock"));
    }

    public Scheduler(ScheduleDao dao, AudioEngine audio, Listener listener, Path lockPath) {
        this(dao, audio == null ? null : audio::play, listener, lockPath);
    }

    public Scheduler(ScheduleDao dao, Player player, Listener listener, Path lockPath) {
        this.dao = dao;
        this.player = player;
        this.listener = listener == null ? (k, p) -> { } : listener;
        this.lockPath = lockPath;
        this.owner = System.getProperty("user.name", "user") + "-" +
                ProcessHandle.current().pid() + "-" +
                UUID.randomUUID().toString().replace("-", "").substring(0, 8);
    }

    public String owner() { return owner; }

    /** 设置 agent 下载素材用的主机地址，如 http://192.168.1.10:8080。 */
    public void setBaseUrl(String baseUrl) {
        if (baseUrl != null && !baseUrl.isBlank()) {
            this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        }
    }

    public String baseUrl() { return baseUrl; }

    // ---------------- 生命周期 ----------------
    public void start() throws Exception {
        if (running) return;
        acquireLock();
        int recovered;
        try {
            // 先把超时的 agent 指令标记完成，释放 state_id 唯一键，
            // 再放回待播队列，否则远程节点重新下发会被 INSERT OR IGNORE 挡住
            dao.recoverStaleCommands(CLAIM_TIMEOUT_SEC);
            recovered = dao.recoverStaleClaims(CLAIM_TIMEOUT_SEC);
        } catch (Exception e) {
            releaseLock();
            throw e;
        }
        stopFlag.set(false);
        lastNow = LocalDateTime.now();
        lastTickMs = Clock.monotonicMs();   // 启动这一刻作为节拍基准
        thread = new Thread(this::loop, "Scheduler");
        thread.setDaemon(true);
        thread.start();
        running = true;
        dao.addLog("info", "system", "调度引擎已启动" +
                (recovered > 0 ? "（已恢复 " + recovered + " 个陈旧占位）" : ""), null, null, null);
        fire("started", payload("recovered", recovered));
    }

    public void stop() throws Exception {
        if (!running) return;
        stopFlag.set(true);
        Thread t = thread;
        if (t != null) {
            try { t.join(5000); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
        thread = null;
        running = false;
        releaseLock();
        dao.addLog("info", "system", "调度引擎已停止", null, null, null);
        fire("stopped", payload());
    }

    public boolean isRunning() {
        return running && thread != null && thread.isAlive();
    }

    /** 手动恢复：与 start() 保持一致，先释放陈旧终端指令的唯一键，再放回待播队列。 */
    public int recover() throws Exception {
        dao.recoverStaleCommands(CLAIM_TIMEOUT_SEC);
        return dao.recoverStaleClaims(CLAIM_TIMEOUT_SEC);
    }

    // ---------------- 进程单例锁 ----------------
    private void acquireLock() throws Exception {
        Path abs = lockPath.toAbsolutePath();
        Files.createDirectories(abs.getParent());
        lockChannel = FileChannel.open(abs, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        try {
            fileLock = lockChannel.tryLock();       // 非阻塞，拿不到立即返回 null
        } catch (OverlappingFileLockException e) {
            fileLock = null;
        }
        if (fileLock == null) {
            lockChannel.close();
            lockChannel = null;
            throw new IllegalStateException("另一个调度实例正在运行（" + abs + "）");
        }
        lockChannel.truncate(0);
        lockChannel.write(ByteBuffer.wrap(owner.getBytes(StandardCharsets.UTF_8)));
    }

    private void releaseLock() {
        try { if (fileLock != null) fileLock.release(); } catch (Exception ignored) { }
        try { if (lockChannel != null) lockChannel.close(); } catch (Exception ignored) { }
        fileLock = null;
        lockChannel = null;
    }

    // ---------------- 暂停 ----------------
    public void pause() throws Exception {
        dao.setPaused(true);
        dao.addLog("warn", "manual", "调度已暂停", null, null, null);
        fire("paused", payload());
    }

    public void resume() throws Exception {
        dao.setPaused(false);
        lastNow = LocalDateTime.now();   // 暂停期间的时间差不算跳变
        dao.addLog("info", "manual", "调度已恢复", null, null, null);
        fire("resumed", payload());
    }

    public boolean isPaused() throws Exception { return dao.isPaused(); }

    // ---------------- 主循环 ----------------
    private void loop() {
        while (!stopFlag.get()) {
            try {
                tick();
            } catch (Exception e) {
                try { dao.addLog("error", "system", "调度循环异常", stackTrace(e), null, null); }
                catch (Exception ignored) { }
            }
            try { Thread.sleep(TICK_SECONDS * 1000); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
        }
    }

    /** 单次检查。单元测试直接调它，不用起线程。 */
    public void tick() throws Exception {
        LocalDateTime now = LocalDateTime.now();

        // 系统时间跳变：往前调会狂播，往后调会哑火——直接停这一拍并告警
        String jump = Clock.checkTimeJump(now, lastNow, JUMP_THRESHOLD_SEC);
        lastNow = now;
        if (jump != null) {
            dao.addLog("error", "system", "系统时间跳变：" + jump, null, null, null);
            fire("time_jump", payload("direction", jump, "at", Clock.nowStr()));
            return;
        }

        // 单调时钟：检测休眠/长时间阻塞，只告警不改排程
        long ms = Clock.monotonicMs();
        if (lastTickMs != 0 && ms - lastTickMs > 5000) {
            long delta = (ms - lastTickMs) / 1000;
            dao.addLog("error", "system", "调度中断 " + delta + " 秒（电脑休眠或程序阻塞）",
                    null, null, null);
            fire("time_jump", payload("direction", "stalled", "delta_sec", delta));
        }
        lastTickMs = ms;

        if (dao.isPaused()) return;

        Optional<ScheduleState> hit = dao.claimNext(now, owner);
        if (hit.isEmpty()) return;
        ScheduleState row = hit.get();

        long late;
        try { late = Duration.between(Clock.parseDt(row.plannedAt()), now).getSeconds(); }
        catch (Exception e) { late = 0; }
        int lateLimit = lateSeconds();
        if (late > lateLimit) {
            finish(row, false, "迟到 " + late + " 秒，超过 " + lateLimit + " 秒阈值不补播", "skipped");
            return;
        }

        String machine = row.machineId();
        boolean remote = machine != null && !machine.isBlank();

        if (remote) {
            // 远程节点：素材经 HTTP 下载，不检查主机本地路径
            if (row.mediaId() == null) {
                finish(row, false, "节点未配置素材（远程播放）", "failed");
                return;
            }
            Map<String, Object> pl = toPayload(row);
            pl.put("media_url", baseUrl + "/api/media/" + row.mediaId() + "/stream");
            pl.put("machine_id", machine);
            String cmdJson;
            try {
                cmdJson = new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(pl);
            } catch (Exception e) {
                finish(row, false, "指令序列化失败：" + e.getMessage(), "failed");
                return;
            }
            boolean queued = dao.enqueueCommand(row.id(), machine, cmdJson);
            if (!queued) {
                // 已入队过（重复占位）：不重复播，留给原指令回执
                dao.addLog("warn", "agent", "指令已存在，跳过重复下发 state_id=" + row.id(),
                        null, row.scheduleId(), null);
            }
            fire("play", pl);
            return;
        }

        String wav = row.filePath() == null ? "" : row.filePath();
        if (wav.isBlank() || !new File(wav).exists()) {
            finish(row, false, "音频文件缺失：" +
                    (wav.isBlank() ? "（节点未配置素材）" : wav), "failed");
            return;
        }

        if (player == null) {
            // ★ 界面路径：只发事件，绝不预先写 fired_at（等主线程 reportResult）
            fire("play", toPayload(row));
            return;
        }

        // 后端直连路径：同样发 play 事件（生命周期统一），播放结束回调即回执
        fire("play", toPayload(row));
        long sid = row.id();
        int vol = row.volume() > 0 ? row.volume() : 80;
        boolean accepted = player.play(wav, vol, row.fadeSec(), "schedule", (playing, err) -> {
            if (!playing) {
                try { reportResult(sid, err == null, err == null ? "" : err); }
                catch (Exception ignored) { /* 回执失败留给 recoverStaleClaims 兜底 */ }
            }
        });
        if (!accepted) reportResult(sid, false, "AudioEngine 拒绝播放");
    }

    /** 主线程回执。result 不传时按 ok 写 success/failed；手动触发成功写 manual。 */
    public boolean reportResult(long stateId, boolean ok, String message) throws Exception {
        return reportResult(stateId, ok, message, null);
    }

    public boolean reportResult(long stateId, boolean ok, String message, String result) throws Exception {
        String r = result;
        if (r == null) {
            r = !ok ? "failed" : (manualIds.contains(stateId) ? "manual" : "success");
        }
        boolean written = dao.reportResult(stateId, r, message == null ? "" : message);
        if (written) {
            String level = "failed".equals(r) ? "error" : "info";
            dao.addLog(level, "schedule", "节点结果：" + r, message, null, r);
            fire(r, payload("state_id", stateId, "message", message));
        }
        manualIds.remove(stateId);
        return written;
    }

    private void finish(ScheduleState row, boolean ok, String message, String result) throws Exception {
        dao.reportResult(row.id(), result, message);
        String level = "failed".equals(result) ? "error" : ("skipped".equals(result) ? "warn" : "info");
        dao.addLog(level, "schedule", "节点结果：" + result, message, row.scheduleId(), result);
        fire(result, toPayload(row));
    }

    private int lateSeconds() {
        try {
            String v = dao.getSetting("late_seconds");
            return v == null ? LATE_SECONDS : Integer.parseInt(v);
        } catch (Exception e) {
            return LATE_SECONDS;
        }
    }

    // ---------------- 人工操作 ----------------
    public boolean manualFire(long stateId) throws Exception {
        Optional<ScheduleState> hit = dao.getState(stateId);
        if (hit.isEmpty()) return false;
        ScheduleState row = hit.get();
        manualIds.add(stateId);
        String machine = row.machineId();
        if (machine != null && !machine.isBlank()) {
            if (row.mediaId() == null) {
                manualIds.remove(stateId);
                return false;
            }
            Map<String, Object> pl = toPayload(row);
            pl.put("manual", true);
            pl.put("media_url", baseUrl + "/api/media/" + row.mediaId() + "/stream");
            pl.put("machine_id", machine);
            try {
                String json = new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(pl);
                dao.enqueueCommand(stateId, machine, json);
            } catch (Exception e) {
                manualIds.remove(stateId);
                return false;
            }
            fire("play", pl);
            return true;
        }
        if (player == null) {
            Map<String, Object> pl = toPayload(row);
            pl.put("manual", true);
            fire("play", pl);
            return true;
        }
        long sid = row.id();
        boolean accepted = player.play(row.filePath() == null ? "" : row.filePath(),
                row.volume() > 0 ? row.volume() : 80, row.fadeSec(), "schedule", (playing, err) -> {
                    if (!playing) {
                        try { reportResult(sid, err == null, err == null ? "" : err); }
                        catch (Exception ignored) { }
                    }
                });
        if (!accepted) reportResult(sid, false, "手动播放失败");
        return true;
    }

    public void skip(long stateId) throws Exception {
        boolean written = dao.reportResult(stateId, "skipped", "人工跳过");
        if (written) {
            dao.addLog("warn", "manual", "人工跳过节点 id=" + stateId, null, null, "skipped");
            fire("skipped", payload("state_id", stateId));
        }
    }

    /** 应急广播：抢占当前播放，不碰待触发行状态。 */
    public void emergency(String wavPath) throws Exception {
        dao.addLog("warn", "manual", "应急广播", wavPath == null ? "" : wavPath, null, null);
        if (player != null && wavPath != null && !wavPath.isBlank()) {
            player.play(wavPath, 100, 0, "emergency", null);
        }
        fire("emergency", payload("wav_path", wavPath));
    }

    // ---------------- 工具 ----------------
    private void fire(String kind, Map<String, Object> pl) {
        try { listener.on(kind, pl); } catch (Exception ignored) { }
    }

    private static Map<String, Object> payload(Object... kv) {
        Map<String, Object> m = new HashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    private static Map<String, Object> toPayload(ScheduleState r) {
        Map<String, Object> m = payload(
                "state_id", r.id(), "schedule_id", r.scheduleId(), "node_id", r.nodeId(),
                "file_path", r.filePath(), "volume", r.volume(), "fade_sec", r.fadeSec(),
                "schedule_title", r.scheduleTitle(), "node_title", r.nodeTitle(),
                "offset_sec", r.offsetSec(), "planned_at", r.plannedAt());
        return m;
    }

    private static String stackTrace(Throwable e) {
        StringWriter w = new StringWriter();
        e.printStackTrace(new PrintWriter(w));
        return w.toString();
    }
}
