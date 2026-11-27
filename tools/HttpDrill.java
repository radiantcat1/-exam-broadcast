import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ringing.exam.core.MediaGenerator;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * HTTP 全流程联调：只通过 REST 接口操作，验证真服务上的完整链路。
 * 用法：先启动服务，再 java -cp "target/classes;<依赖>" HttpDrill [baseUrl]
 */
public class HttpDrill {
    static final ObjectMapper JSON = new ObjectMapper();
    static final HttpClient HTTP = HttpClient.newHttpClient();
    static String base = "http://localhost:8080";

    static JsonNode call(String method, String path, Object body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path))
                .header("Accept", "application/json");
        if (body != null) {
            b.header("Content-Type", "application/json")
                    .method(method, HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)));
        } else {
            b.method(method, HttpRequest.BodyPublishers.noBody());
        }
        HttpResponse<String> r = HTTP.send(b.build(), HttpResponse.BodyHandlers.ofString());
        if (r.statusCode() != 200) throw new IllegalStateException("HTTP " + r.statusCode() + " " + path);
        JsonNode n = JSON.readTree(r.body());
        if (!n.path("success").asBoolean()) throw new IllegalStateException(path + " -> " + n);
        return n.path("data");
    }

    static JsonNode get(String p) throws Exception { return call("GET", p, null); }
    static JsonNode post(String p, Object b) throws Exception { return call("POST", p, b); }

    static void step(int n, String title) {
        System.out.println("\n=== " + n + ". " + title + " ===");
    }

    public static void main(String[] args) throws Exception {
        if (args.length > 0) base = args[0];
        System.out.println("目标服务: " + base);

        // 0. 服务健康检查
        step(0, "服务状态（应为 running + paused=门禁锁住）");
        JsonNode status = get("/api/system/status");
        System.out.println(status);
        if (!status.path("running").asBoolean()) throw new IllegalStateException("调度引擎未启动");

        // 1. 开机自检：当前应 ready=false
        step(1, "开机自检门禁（全勾前必须锁住）");
        JsonNode pf = get("/api/preflight");
        System.out.println("ready=" + pf.path("ready") + ", paused=" + pf.path("paused"));
        for (JsonNode c : pf.path("checks")) {
            System.out.println("  " + c.path("label") + " | auto_ok=" + c.path("auto_ok")
                    + " | " + c.path("detail"));
        }

        // 2. 造 3 个节点：考前5分钟 / 开考 / 5分钟后（压缩成秒级做演练）
        step(2, "登记素材 + 建时间轴节点（秒级压缩演练）");
        Path dir = Files.createTempDirectory("ringing-httpdrill-");
        String wav = dir.resolve("beep.wav").toString();
        if (!MediaGenerator.makeToneWav(wav, 0.3, 880)) throw new IllegalStateException("WAV 生成失败");
        JsonNode media = post("/api/media", Map.of("name", "演练提示音", "file_path", wav));
        long mid = media.path("media_id").asLong();
        post("/api/media/" + mid + "/approve?approved=true", null);

        JsonNode col = post("/api/collections", Map.of("name", "演练科目-" + System.currentTimeMillis(),
                "duration_min", 120));
        long cid = col.path("collection_id").asLong();
        long[] offsets = {-5, 0, 5};
        String[] titles = {"考前5分钟", "现在开考", "5分钟后收卷"};
        for (int i = 0; i < offsets.length; i++) {
            post("/api/nodes", Map.of(
                    "collection_id", cid, "offset_sec", offsets[i], "title", titles[i],
                    "media_id", mid, "volume", 80, "fade_sec", 0, "sort_order", i + 1));
        }
        System.out.println("集合 " + cid + "，素材 " + mid + "，3 个节点已建");

        // 3. 建日程：开考时间 = 现在 + 5 秒（所以 -5 的节点此刻就该响）
        step(3, "开考时间设为 5 秒后，建日程");
        String when = LocalDateTime.now().plusSeconds(5)
                .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
        JsonNode sch = post("/api/schedules", Map.of(
                "collection_id", cid, "title", "HTTP 全流程演练",
                "exam_date", when.substring(0, 10), "start_time", when.substring(11)));
        long sid = sch.path("schedule_id").asLong();
        System.out.println("日程 " + sid + "，待触发行 " + sch.path("pending"));

        // 4. 自检全勾 -> ready，调度解除暂停
        step(4, "四项自检全勾，解除门禁");
        for (String key : List.of("time", "media", "schedule", "drill_mode")) {
            Map<String, Object> ack = new LinkedHashMap<>();
            ack.put("key", key);
            ack.put("acknowledged", true);
            JsonNode r = post("/api/preflight/ack", ack);
            System.out.println("  " + key + " -> ready=" + r.path("ready") + ", paused=" + r.path("paused"));
        }

        // 5. 等待自动触发（-5 / 0 / +5 三个时刻，留 4 秒余量）
        step(5, "等待 14 秒，让调度自动播报三个节点");
        Thread.sleep(14000);

        // 6. 核对结果
        step(6, "核对数据库结果（应全部 success）");
        JsonNode states = get("/api/schedules/" + sid + "/states");
        int ok = 0;
        for (JsonNode s : states.path("states")) {
            System.out.println("  " + s.path("node_title") + " @ " + s.path("planned_at")
                    + " -> " + s.path("result") + " / " + (s.path("message").isNull() ? "" : s.path("message")));
            if ("success".equals(s.path("result").asText())) ok++;
        }
        int total = states.path("states").size();

        step(7, "事件流（应含 play / audio_start / success / audio_end）");
        JsonNode ev = get("/api/system/events?limit=100&since=0");
        for (JsonNode e : ev.path("events")) {
            System.out.println("  #" + e.path("seq") + " " + e.path("kind")
                    + (e.has("node_title") ? " (" + e.path("node_title") + ")" : ""));
        }

        System.out.println("\n=== 联调结果: " + ok + "/" + total + " 成功 ===");
        if (total != 3 || ok != total) System.exit(1);
    }
}
