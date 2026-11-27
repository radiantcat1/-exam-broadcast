package com.ringing.exam.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.ringing.exam.core.AudioEngine;

import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 考场终端 agent：长轮询主机拉指令 → 下载素材 → 本机声卡播放 → 回执。
 * 独立 main，打成 agent 包部署到每台考场机；不连数据库，只走 HTTP。
 */
public class AgentMain {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("HH:mm:ss");

    private final String baseUrl;
    private final String machineId;
    private final String name;
    private final String room;
    private final long pollMs;
    private final int volumeOverride;
    private final Path cacheDir;
    private final AudioEngine audio = new AudioEngine();
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5)).build();
    private volatile boolean running = true;

    public AgentMain(String baseUrl, String machineId, String name, String room,
                     long pollMs, int volumeOverride, Path cacheDir) {
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.machineId = machineId;
        this.name = name;
        this.room = room;
        this.pollMs = pollMs;
        this.volumeOverride = volumeOverride;
        this.cacheDir = cacheDir;
    }

    public static void main(String[] args) throws Exception {
        String baseUrl = arg(args, "--host", "http://localhost:8080");
        String machineId = arg(args, "--machine", null);
        if (machineId == null || machineId.isBlank()) {
            System.err.println("必须指定 --machine <终端ID>，例如 --machine A01");
            System.exit(2);
        }
        String name = arg(args, "--name", machineId);
        String room = arg(args, "--room", "");
        long pollMs = Long.parseLong(arg(args, "--poll-ms", "1000"));
        int volume = Integer.parseInt(arg(args, "--volume", "0"));
        Path cache = Path.of(arg(args, "--cache", "agent-cache"));

        AgentMain agent = new AgentMain(baseUrl, machineId, name, room, pollMs, volume, cache);
        Runtime.getRuntime().addShutdownHook(new Thread(agent::shutdown));
        agent.run();
    }

    private static String arg(String[] args, String key, String def) {
        for (int i = 0; i < args.length - 1; i++) {
            if (key.equals(args[i])) return args[i + 1];
        }
        return def;
    }

    private void shutdown() {
        running = false;
        try { audio.close(); } catch (Exception ignored) { }
        log("已停止");
    }

    public void run() {
        if (!register()) {
            log("注册失败，主机不可达或地址错误：" + baseUrl);
            return;
        }
        log("上线成功，主机 " + baseUrl + "，轮询 " + pollMs + "ms");
        while (running) {
            try {
                poll();
            } catch (Exception e) {
                log("轮询异常：" + e.getMessage() + "，3 秒后重连");
                sleep(3000);
            }
            sleep(pollMs);
        }
    }

    private boolean register() {
        try {
            Map<String, Object> body = Map.of(
                    "machine_id", machineId, "name", name,
                    "room", room, "version", "agent-1.0");
            String r = post("/api/agents/register", JSON.writeValueAsString(body));
            Map<String, Object> resp = JSON.readValue(r, new TypeReference<>() { });
            if (Boolean.TRUE.equals(resp.get("success"))) {
                log("注册成功");
                return true;
            }
            log("注册被拒：" + resp.get("message"));
        } catch (Exception e) {
            log("注册异常：" + e.getMessage());
        }
        return false;
    }

    @SuppressWarnings("unchecked")
    private void poll() throws Exception {
        String r = post("/api/agents/" + encode(machineId) + "/poll", "{}");
        Map<String, Object> resp = JSON.readValue(r, new TypeReference<Map<String, Object>>() { });
        if (!Boolean.TRUE.equals(resp.get("success"))) {
            log("拉指令失败：" + resp.get("message"));
            return;
        }
        // 主机统一响应 {success,message,data:{...}}，指令在 data.commands，不在顶层。
        // 早期版本直读 resp.commands，导致指令被标记 delivered 却永远不播放、不回执。
        Object dataObj = resp.get("data");
        Map<String, Object> data = dataObj instanceof Map<?, ?> m
                ? (Map<String, Object>) m : Map.of();
        Object cmdsObj = data.get("commands");
        if (!(cmdsObj instanceof List<?> cmds) || cmds.isEmpty()) return;
        log("收到 " + cmds.size() + " 条播报指令");
        for (Object o : cmds) {
            if (!(o instanceof Map<?, ?> raw)) continue;
            handleCommand((Map<String, Object>) raw);
        }
    }

    @SuppressWarnings("unchecked")
    private void handleCommand(Map<String, Object> cmd) {
        long stateId = ((Number) cmd.get("state_id")).longValue();
        String title = str(cmd.get("node_title"));

        try {
            String url = str(cmd.get("media_url"));
            if (url.isEmpty()) throw new IllegalStateException("指令缺 media_url");

            Path wav = download(url, stateId);
            int vol = volumeOverride > 0 ? volumeOverride
                    : (cmd.get("volume") instanceof Number n ? Math.max(0, Math.min(100, n.intValue())) : 80);
            double fade = cmd.get("fade_sec") instanceof Number n ? n.doubleValue() : 0.0;
            log("播放 #" + stateId + " " + title + " 音量" + vol + " 淡化" + fade + "s");

            CountDownLatch done = new CountDownLatch(1);
            boolean accepted = audio.play(wav.toString(), vol, fade, "schedule", (playing, err) -> {
                if (!playing) done.countDown();
            });
            if (!accepted) throw new IllegalStateException("本机音频引擎拒绝播放");
            // 超时兜底：部分声卡/驱动不触发 LineListener.STOP 事件，await() 会永久卡死，
            // 导致该终端既不出声也不回执。按素材时长估算上限，超时即停播、判失败并上报。
            long waitSec = Math.max(15, Math.min(180, estimateWavSeconds(wav) + 15));
            if (!done.await(waitSec, TimeUnit.SECONDS)) {
                try { audio.stop(); } catch (Exception ignored) { }
                throw new IllegalStateException("播放超时（" + waitSec
                        + "s 未收到结束回执），可能本机声卡异常或未接音箱");
            }

            report(stateId, true, "本机播放完成");
            finishCommand(str(cmd.get("command_id")), "success");
            log("回执成功 #" + stateId);
        } catch (Exception e) {
            log("播放失败 #" + stateId + "：" + e.getMessage());
            try {
                report(stateId, false, "终端播放失败：" + e.getMessage());
                finishCommand(str(cmd.get("command_id")), "failed");
            } catch (Exception ignored) { /* 回执失败留给主机超时兜底 */ }
        }
    }

    private Path download(String url, long stateId) throws Exception {
        Files.createDirectories(cacheDir);
        Path target = cacheDir.resolve("state-" + stateId + ".wav");
        // 已缓存且大小一致就复用（断网重播已下载素材）
        if (Files.isRegularFile(target) && Files.size(target) > 44) return target;

        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(30)).GET().build();
        HttpResponse<InputStream> resp = http.send(req, HttpResponse.BodyHandlers.ofInputStream());
        if (resp.statusCode() != 200) throw new IllegalStateException("素材下载 HTTP " + resp.statusCode());
        Path tmp = target.resolveSibling(target.getFileName() + ".part");
        try (InputStream in = resp.body()) {
            Files.copy(in, tmp, StandardCopyOption.REPLACE_EXISTING);
        }
        Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        return target;
    }

    /** 读 WAV 头估算播放时长（秒）；解析失败给 10 秒保底，用于播放超时兜底。 */
    private static long estimateWavSeconds(Path wav) {
        try (InputStream in = Files.newInputStream(wav)) {
            byte[] h = in.readNBytes(44);
            if (h.length >= 44 && h[0] == 'R' && h[1] == 'I' && h[2] == 'F' && h[3] == 'F') {
                long byteRate = u32(h, 28);
                long dataSize = u32(h, 40);
                if (byteRate > 0 && dataSize > 0) return Math.max(1, dataSize / byteRate + 1);
            }
        } catch (Exception ignored) { }
        return 10;
    }

    private static long u32(byte[] b, int off) {
        return ((long) (b[off + 3] & 0xff) << 24) | ((long) (b[off + 2] & 0xff) << 16)
                | ((long) (b[off + 1] & 0xff) << 8) | (b[off] & 0xff);
    }

    private void report(long stateId, boolean ok, String message) throws Exception {
        Map<String, Object> body = Map.of("ok", ok, "message", message);
        String r = post("/api/states/" + stateId + "/report", JSON.writeValueAsString(body));
        Map<String, Object> resp = JSON.readValue(r, new TypeReference<Map<String, Object>>() { });
        if (!Boolean.TRUE.equals(resp.get("success"))) throw new IllegalStateException("回执被拒：" + resp.get("message"));
    }

    private void finishCommand(String commandId, String result) throws Exception {
        if (commandId.isEmpty()) return;
        // 主机没有单独的 finish 接口；report 已使 state 完成，指令行由下次 poll 跳过。
        // 这里仅保留扩展点，不额外请求。
    }

    private String post(String path, String body) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json; charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        return http.send(req, HttpResponse.BodyHandlers.ofString()).body();
    }

    private static String str(Object o) { return o == null ? "" : String.valueOf(o); }

    private static String encode(String s) {
        return java.net.URLEncoder.encode(s, java.nio.charset.StandardCharsets.UTF_8);
    }

    private static void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    private static void log(String msg) {
        System.out.println("[" + LocalDateTime.now().format(FMT) + "] " + msg);
        System.out.flush();   // 后台/重定向运行时保证日志实时可见
    }
}
