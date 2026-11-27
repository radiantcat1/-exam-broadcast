package com.ringing.exam.web;

import com.ringing.exam.core.AudioEngine;
import com.ringing.exam.core.Scheduler;
import com.ringing.exam.db.ScheduleDao;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.nio.file.Path;

/** 把核心层装配成 Bean：音频可关（界面回执路径），调度可关（测试/演练）。 */
@Configuration
public class AppConfig {

    @Bean(destroyMethod = "stop")
    public Scheduler scheduler(ScheduleDao dao, EventHub hub,
                               @Value("${exam.audio.enabled:true}") boolean audioEnabled,
                               @Value("${exam.scheduler.auto-start:true}") boolean autoStart,
                               @Value("${exam.preflight.required:true}") boolean preflightRequired,
                               @Value("${exam.scheduler.lock-path:data/.instance.lock}") String lockPath,
                               @Value("${exam.agent.base-url:http://localhost:8080}") String baseUrl)
            throws Exception {
        AudioEngine audio = null;
        if (audioEnabled) {
            audio = new AudioEngine();
            // 播放状态统一进事件中心；节点结果由 Scheduler 的回调负责，这里只做可观测
            audio.setStateCallback((playing, err) ->
                    hub.on(playing ? "audio_start" : "audio_end",
                            java.util.Map.of("playing", playing, "error", err == null ? "" : err)));
        }
        Scheduler s = new Scheduler(dao, audio, hub, Path.of(lockPath));
        s.setBaseUrl(baseUrl);
        if (autoStart) {
            s.start();
            // ★ 开机自检门禁：默认锁住，全勾后由 PreflightController 解除。
            if (preflightRequired) s.pause();
        }
        return s;
    }
}
