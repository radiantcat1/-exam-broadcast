package com.ringing.exam.preflight;

import com.ringing.exam.core.Scheduler;
import com.ringing.exam.web.ApiResponse;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/** 开机自检界面接口：全勾后自动解除暂停，进入待命。 */
@RestController
@RequestMapping("/api/preflight")
public class PreflightController {
    private final PreflightService preflight;
    private final Scheduler scheduler;

    public PreflightController(PreflightService preflight, Scheduler scheduler) {
        this.preflight = preflight;
        this.scheduler = scheduler;
    }

    @GetMapping
    public ApiResponse get() throws Exception {
        return ApiResponse.ok(Map.of(
                "checks", preflight.checks(),
                "ready", preflight.isReady(),
                "paused", scheduler.isPaused()));
    }

    @PostMapping("/ack")
    public ApiResponse ack(@RequestBody Map<String, Object> body) throws Exception {
        String key = String.valueOf(body.get("key"));
        boolean value = Boolean.TRUE.equals(body.get("acknowledged"));
        preflight.acknowledge(key, value);
        boolean ready = preflight.isReady();
        // 全勾即进入待命；撤回任一项立刻重新锁住
        if (ready && scheduler.isRunning() && scheduler.isPaused()) scheduler.resume();
        if (!ready && scheduler.isRunning() && !scheduler.isPaused()) scheduler.pause();
        return ApiResponse.ok(Map.of("ready", ready, "paused", scheduler.isPaused()));
    }

    /** 重来一遍：清勾选并重新锁住调度。 */
    @PostMapping("/reset")
    public ApiResponse reset() throws Exception {
        preflight.reset();
        if (scheduler.isRunning() && !scheduler.isPaused()) scheduler.pause();
        return ApiResponse.ok(Map.of("ready", false, "paused", true));
    }
}
