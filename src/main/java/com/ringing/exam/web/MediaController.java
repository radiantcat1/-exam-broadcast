package com.ringing.exam.web;

import com.ringing.exam.core.MediaGenerator;
import com.ringing.exam.db.ScheduleDao;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;

/** 素材登记 / 审核 / 试听 / 日志查询。审核标记是防「无声却记 success」的前置门槛。 */
@RestController
@RequestMapping("/api")
public class MediaController {
    private final ScheduleDao dao;

    public MediaController(ScheduleDao dao) { this.dao = dao; }

    @GetMapping("/media")
    public ApiResponse media() throws Exception { return ApiResponse.ok(dao.listMedia()); }

    /** 登记素材；默认未审核，必须 approve 后才能被节点引用。 */
    @PostMapping("/media")
    public ApiResponse addMedia(@RequestBody Map<String, Object> body) throws Exception {
        String name = String.valueOf(body.get("name"));
        String path = String.valueOf(body.get("file_path"));
        long id = dao.addMedia(name, path, 0);
        return ApiResponse.ok(Map.of("media_id", id, "reviewed", 0));
    }

    @PostMapping("/media/{id}/approve")
    public ApiResponse approve(@PathVariable long id,
                               @RequestParam(defaultValue = "true") boolean approved) throws Exception {
        int n = dao.approveMedia(id, approved);
        return n == 1 ? ApiResponse.ok(Map.of("media_id", id, "reviewed", approved))
                : ApiResponse.fail("素材不存在 id=" + id);
    }

    /**
     * 浏览器 <audio> 不能读本地绝对路径，试听必须走 HTTP。
     * 支持 Range 请求（Chrome/Edge 播放 WAV 会带 Range 头）。
     */
    @GetMapping("/media/{id}/stream")
    public ResponseEntity<byte[]> stream(@PathVariable long id,
                                         @RequestHeader(value = HttpHeaders.RANGE, required = false) String range) {
        try {
            Map<String, Object> hit = dao.listMedia().stream()
                    .filter(m -> ((Number) m.get("id")).longValue() == id)
                    .findFirst().orElse(null);
            if (hit == null) return ResponseEntity.notFound().build();
            Path p = Path.of(String.valueOf(hit.get("file_path")));
            if (!Files.isRegularFile(p)) return ResponseEntity.notFound().build();
            byte[] all = Files.readAllBytes(p);

            HttpHeaders headers = new HttpHeaders();
            headers.set(HttpHeaders.CONTENT_TYPE, "audio/wav");
            headers.set(HttpHeaders.ACCEPT_RANGES, "bytes");
            headers.set(HttpHeaders.CACHE_CONTROL, "no-store");

            if (range != null && range.startsWith("bytes=")) {
                String spec = range.substring(6).trim();
                int dash = spec.indexOf('-');
                if (dash > 0) {
                    try {
                        long start = Long.parseLong(spec.substring(0, dash));
                        long end = spec.length() > dash + 1
                                ? Long.parseLong(spec.substring(dash + 1)) : all.length - 1L;
                        end = Math.min(end, all.length - 1L);
                        if (start >= 0 && start < all.length && start <= end) {
                            byte[] part = Arrays.copyOfRange(all, (int) start, (int) end + 1);
                            headers.set(HttpHeaders.CONTENT_RANGE,
                                    "bytes " + start + "-" + end + "/" + all.length);
                            return new ResponseEntity<>(part, headers, HttpStatus.PARTIAL_CONTENT);
                        }
                    } catch (NumberFormatException ignored) {
                        // 非法的 Range 头：按全量返回
                    }
                }
            }
            return new ResponseEntity<>(all, headers, HttpStatus.OK);
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();
        }
    }

    /** 生成提示音并登记为「未审核」素材，试听确认后再审核。 */
    @PostMapping("/media/generate-beep")
    public ApiResponse generateBeep(@RequestBody Map<String, Object> body) throws Exception {
        String name = body.get("name") == null ? "提示音" : String.valueOf(body.get("name"));
        double sec = body.get("seconds") == null ? 1.0 : ((Number) body.get("seconds")).doubleValue();
        sec = Math.max(0.2, Math.min(sec, 60));
        Path dir = Path.of("data", "media");
        Files.createDirectories(dir);
        Path wav = dir.resolve("beep-" + System.currentTimeMillis() + ".wav");
        if (!MediaGenerator.makeToneWav(wav.toString(), sec, 880)) {
            return ApiResponse.fail("提示音生成失败");
        }
        String path = wav.toAbsolutePath().normalize().toString().replace('\\', '/');
        long id = dao.addMedia(name, path, 0);
        return ApiResponse.ok(Map.of("media_id", id, "file_path", path,
                "duration_sec", MediaGenerator.wavDuration(path), "reviewed", 0));
    }

    /** F 屏日志：status 按 result 口径 all/success/failed/skipped/manual。 */
    @GetMapping("/logs")
    public ApiResponse logs(@RequestParam(defaultValue = "7") int days,
                            @RequestParam(defaultValue = "all") String status) {
        try { return ApiResponse.ok(dao.listLogs(days, status)); }
        catch (Exception e) { return ApiResponse.fail("查询日志失败：" + e.getMessage()); }
    }
}
