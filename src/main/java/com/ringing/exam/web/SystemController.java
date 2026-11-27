package com.ringing.exam.web;

import com.ringing.exam.core.Clock;
import com.ringing.exam.core.Scheduler;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.LinkedHashMap;
import java.util.Map;

/** 系统状态与控制：状态灯、暂停/恢复、应急广播、事件 SSE 推送（保留轮询接口供联调）。 */
@RestController
@RequestMapping("/api/system")
public class SystemController {
    private final Scheduler scheduler;
    private final EventHub hub;
    private final SseHub sse;

    public SystemController(Scheduler scheduler, EventHub hub, SseHub sse) {
        this.scheduler = scheduler;
        this.hub = hub;
        this.sse = sse;
    }

    @GetMapping("/status")
    public ApiResponse status() throws Exception {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("running", scheduler.isRunning());
        m.put("paused", scheduler.isPaused());
        m.put("owner", scheduler.owner());
        m.put("now", Clock.nowStr());
        m.put("eventCursor", hub.cursor());
        return ApiResponse.ok(m);
    }

    @PostMapping("/pause")
    public ApiResponse pause() throws Exception {
        scheduler.pause();
        return ApiResponse.ok(Map.of("paused", true));
    }

    @PostMapping("/resume")
    public ApiResponse resume() throws Exception {
        scheduler.resume();
        return ApiResponse.ok(Map.of("paused", false));
    }

    @PostMapping("/emergency")
    public ApiResponse emergency(@RequestBody(required = false) Map<String, Object> body) throws Exception {
        String wav = body == null ? null : (String) body.get("wav_path");
        scheduler.emergency(wav);
        return ApiResponse.ok(Map.of("wav_path", wav == null ? "" : wav));
    }

    /** 保留的轮询接口（联调/排错用）：since 是上次拿到的最大 seq，默认取最近 100 条。 */
    @GetMapping("/events")
    public ApiResponse events(@RequestParam(defaultValue = "100") int limit,
                              @RequestParam(defaultValue = "0") long since) {
        return ApiResponse.ok(Map.of("events", hub.recent(limit, since), "cursor", hub.cursor()));
    }

    /**
     * SSE 直播流：首次可用 ?since=N 指定起点；浏览器重连会自动带 Last-Event-ID，
     * 服务端按 seq 补发缓存里的事件，前端按 seq 去重即可保证不断流、不重复。
     */
    @GetMapping(value = "/events/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter eventStream(@RequestParam(defaultValue = "0") long since,
                                  @RequestHeader(value = "Last-Event-ID", required = false) String lastEventId) {
        long from = since;
        if (lastEventId != null && !lastEventId.isBlank()) {
            try { from = Long.parseLong(lastEventId.trim()); }
            catch (NumberFormatException ignored) { }
        }
        return sse.connect(from);
    }

    /** 手动跑一次 tick：演练和排错用，不由前端常规调用。 */
    @PostMapping("/tick")
    public ApiResponse tick() throws Exception {
        scheduler.tick();
        return ApiResponse.ok();
    }
}
