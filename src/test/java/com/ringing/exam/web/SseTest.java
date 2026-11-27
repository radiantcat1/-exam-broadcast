package com.ringing.exam.web;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
        "exam.scheduler.auto-start=false",
        "exam.audio.enabled=false",
        "exam.scheduler.lock-path=target/test-sse-instance.lock"
})
@AutoConfigureMockMvc
class SseTest {
    @Autowired MockMvc mvc;

    static Path DIR;

    @DynamicPropertySource
    static void dbPath(DynamicPropertyRegistry r) throws Exception {
        DIR = Files.createTempDirectory("ringing-sse-");
        r.add("exam.db.path", () -> DIR.resolve("test.db").toString());
    }

    /** EventHub 必须异步分发给订阅者，且不阻塞调用线程。 */
    @Test
    void eventHubFansOutToSubscribers() throws Exception {
        EventHub hub = new EventHub();
        List<Map<String, Object>> got = new CopyOnWriteArrayList<>();
        CountDownLatch latch = new CountDownLatch(2);
        hub.subscribe(e -> { got.add(e); latch.countDown(); });

        long t0 = System.currentTimeMillis();
        hub.on("play", Map.of("state_id", 1));
        hub.on("success", Map.of("state_id", 1));
        assertTrue(System.currentTimeMillis() - t0 < 1000, "分发不能阻塞调度线程");
        assertTrue(latch.await(3, TimeUnit.SECONDS), "订阅者应收到全部事件");

        assertEquals("play", got.get(0).get("kind"));
        assertEquals("success", got.get(1).get("kind"));
        assertEquals(2L, ((Number) got.get(1).get("seq")).longValue());
        hub.shutdown();
    }

    /** SSE 端点应进入异步流（MockMvc 下不 dispatch，媒体类型由端到端实跑校验）。 */
    @Test
    void streamEndpointOpensEventStream() throws Exception {
        MvcResult r = mvc.perform(get("/api/system/events/stream").param("since", "0"))
                .andExpect(status().isOk())
                .andExpect(request().asyncStarted())
                .andReturn();
        assertNotNull(r.getHandler(), "应命中 SSE 端点处理器");
    }

    /** 原轮询接口保留，联调脚本不受影响。 */
    @Test
    void pollingEndpointStillWorks() throws Exception {
        MvcResult r = mvc.perform(get("/api/system/events?since=0&limit=10"))
                .andExpect(status().isOk()).andReturn();
        String body = r.getResponse().getContentAsString();
        assertTrue(body.contains("\"success\":true"), body);
        assertTrue(body.contains("\"events\""), body);
    }
}
