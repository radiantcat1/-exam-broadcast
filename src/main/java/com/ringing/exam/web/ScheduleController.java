package com.ringing.exam.web;

import com.ringing.exam.core.Clock;
import com.ringing.exam.core.Scheduler;
import com.ringing.exam.db.ScheduleDao;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.Map;

/** 日程 / 待触发行 / 人工操作。 */
@RestController
@RequestMapping("/api")
public class ScheduleController {
    private final ScheduleDao dao;
    private final Scheduler scheduler;

    public ScheduleController(ScheduleDao dao, Scheduler scheduler) {
        this.dao = dao;
        this.scheduler = scheduler;
    }

    @GetMapping("/collections")
    public ApiResponse collections() throws Exception { return ApiResponse.ok(dao.listCollections()); }

    @PostMapping("/collections")
    public ApiResponse createCollection(@RequestBody Map<String, Object> body) throws Exception {
        String name = String.valueOf(body.get("name"));
        int duration = body.get("duration_min") == null ? 120
                : ((Number) body.get("duration_min")).intValue();
        try {
            long id = dao.createCollection(name, duration);
            return ApiResponse.ok(Map.of("collection_id", id));
        } catch (Exception e) {
            return ApiResponse.fail("建集合失败：" + e.getMessage());
        }
    }

    @PostMapping("/nodes")
    public ApiResponse createNode(@RequestBody Map<String, Object> body) throws Exception {
        long cid = ((Number) body.get("collection_id")).longValue();
        int offset = ((Number) body.get("offset_sec")).intValue();
        String title = String.valueOf(body.get("title"));
        Integer mid = body.get("media_id") == null ? null
                : ((Number) body.get("media_id")).intValue();
        int vol = body.get("volume") == null ? 80 : ((Number) body.get("volume")).intValue();
        double fade = body.get("fade_sec") == null ? 0 : ((Number) body.get("fade_sec")).doubleValue();
        int order = body.get("sort_order") == null ? 0 : ((Number) body.get("sort_order")).intValue();
        String machineId = body.get("machine_id") == null ? null : String.valueOf(body.get("machine_id"));
        long id = dao.createNode(cid, offset, title, mid, vol, fade, order, machineId);
        return ApiResponse.ok(Map.of("node_id", id));
    }

    /** 改了节点之后重新生成待触发行（已 fired 的不动）。 */
    @PostMapping("/schedules/{id}/regenerate")
    public ApiResponse regenerate(@PathVariable long id) throws Exception {
        int n = dao.regeneratePending(id);
        return ApiResponse.ok(Map.of("pending", n));
    }

    @GetMapping("/schedules")
    public ApiResponse schedules() throws Exception { return ApiResponse.ok(dao.listSchedules()); }

    /** 建日程即生成待触发行（快照素材路径/音量），之后改节点不影响已生成行。 */
    @PostMapping("/schedules")
    public ApiResponse createSchedule(@RequestBody Map<String, Object> body) throws Exception {
        long cid = ((Number) body.get("collection_id")).longValue();
        String title = String.valueOf(body.get("title"));
        String date = String.valueOf(body.get("exam_date"));
        String time = String.valueOf(body.get("start_time"));
        long sid = dao.createSchedule(cid, title, date, time);
        return ApiResponse.ok(Map.of("schedule_id", sid,
                "pending", dao.listPending(sid).size()));
    }

    /** A 屏「即将触发」：待触发行 + 当前时间。 */
    @GetMapping("/schedules/{id}/states")
    public ApiResponse states(@PathVariable long id) throws Exception {
        return ApiResponse.ok(Map.of("now", Clock.nowStr(), "states", dao.listPending(id)));
    }

    @GetMapping("/schedules/{id}/nodes")
    public ApiResponse nodes(@PathVariable long id) throws Exception {
        return ApiResponse.ok(dao.listNodes(id));
    }

    @PostMapping("/states/{id}/report")
    public ApiResponse report(@PathVariable long id, @RequestBody Map<String, Object> body) throws Exception {
        boolean ok = Boolean.TRUE.equals(body.get("ok"));
        String message = body.get("message") == null ? "" : String.valueOf(body.get("message"));
        Object result = body.get("result");
        boolean written = result == null
                ? scheduler.reportResult(id, ok, message)
                : scheduler.reportResult(id, ok, message, String.valueOf(result));
        return ApiResponse.ok(Map.of("written", written));
    }

    /** 手动触发：界面路径只发 play 事件，前端必须回调 /states/{id}/report。 */
    @PostMapping("/states/{id}/fire")
    public ApiResponse fire(@PathVariable long id) throws Exception {
        return ApiResponse.ok(Map.of("accepted", scheduler.manualFire(id)));
    }

    @PostMapping("/states/{id}/skip")
    public ApiResponse skip(@PathVariable long id) throws Exception {
        scheduler.skip(id);
        return ApiResponse.ok();
    }

    /** 补播阈值：0 表示节点超过 120 秒也不跳过（仅演练用，正式考试别动）。 */
    @GetMapping("/settings/late-seconds")
    public ApiResponse lateSeconds() throws Exception {
        // 空库时 settings 里没有这一行；Map.of 不接受 null，必须给默认值兜底
        String raw = dao.getSetting("late_seconds");
        int value = 120;
        if (raw != null) {
            try { value = Integer.parseInt(raw); } catch (NumberFormatException ignored) { }
        }
        return ApiResponse.ok(Map.of("value", value));
    }

    @PostMapping("/settings/late-seconds")
    public ApiResponse setLateSeconds(@RequestBody Map<String, Object> body) throws Exception {
        int v = ((Number) body.get("value")).intValue();
        if (v < 0 || v > 86400) return ApiResponse.fail("late_seconds 必须在 0~86400 之间");
        dao.setSetting("late_seconds", String.valueOf(v));
        return ApiResponse.ok(Map.of("value", v));
    }
}
