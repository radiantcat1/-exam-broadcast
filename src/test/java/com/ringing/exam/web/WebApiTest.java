package com.ringing.exam.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ringing.exam.core.MediaGenerator;
import com.ringing.exam.db.Db;
import com.ringing.exam.db.ScheduleDao;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "exam.scheduler.auto-start=false",
        "exam.audio.enabled=false",
        "exam.scheduler.lock-path=target/test-instance.lock"
})
@AutoConfigureMockMvc
class WebApiTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;

    static Path DIR;
    static ScheduleDao TEST_DAO;

    @DynamicPropertySource
    static void dbPath(DynamicPropertyRegistry r) throws Exception {
        DIR = Files.createTempDirectory("ringing-web-");
        r.add("exam.db.path", () -> DIR.resolve("test.db").toString());
        Db db = new Db(DIR.resolve("test.db").toString());
        db.initSchema();
        TEST_DAO = new ScheduleDao(db);
    }

    private JsonNode fetch(String url) throws Exception {
        MvcResult r = mvc.perform(get(url)).andExpect(status().isOk()).andReturn();
        JsonNode n = json.readTree(r.getResponse().getContentAsString());
        assertTrue(n.path("success").asBoolean(), "接口应返回 success=true: " + n);
        return n.path("data");
    }

    private JsonNode send(String url, Object body) throws Exception {
        MvcResult r = mvc.perform(post(url)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(body)))
                .andExpect(status().isOk()).andReturn();
        JsonNode n = json.readTree(r.getResponse().getContentAsString());
        assertTrue(n.path("success").asBoolean(), "接口应返回 success=true: " + n);
        return n.path("data");
    }

    private void sendEmpty(String url) throws Exception {
        MvcResult r = mvc.perform(post(url)).andExpect(status().isOk()).andReturn();
        JsonNode n = json.readTree(r.getResponse().getContentAsString());
        assertTrue(n.path("success").asBoolean(), "接口应返回 success=true: " + n);
    }

    @Test
    void fullFlowOverHttp() throws Exception {
        // 1. 状态：未启动、未暂停
        JsonNode st = fetch("/api/system/status");
        assertFalse(st.path("running").asBoolean());
        assertFalse(st.path("paused").asBoolean());

        // 2. 素材：登记 -> 未审核 -> 审核
        String wav = DIR.resolve("beep.wav").toString();
        assertTrue(MediaGenerator.makeToneWav(wav, 0.2, 880));
        JsonNode m = send("/api/media", Map.of("name", "提示音", "file_path", wav));
        long mid = m.path("media_id").asLong();
        assertEquals(0, m.path("reviewed").asInt());
        sendEmpty("/api/media/" + mid + "/approve");
        assertEquals(1, fetch("/api/media").get(0).path("reviewed").asInt());

        // 3. 建集合/节点直接走 DAO，日程经 HTTP 建（接口只暴露必要写操作）
        long cid = TEST_DAO.createCollection("语文", 120);
        TEST_DAO.createNode(cid, -2, "考前2分钟", (int) mid, 80, 0, 1);
        String when = LocalDateTime.now().plusSeconds(3)
                .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
        JsonNode s = send("/api/schedules", Map.of(
                "collection_id", cid, "title", "HTTP演练",
                "exam_date", when.substring(0, 10), "start_time", when.substring(11)));
        long sid = s.path("schedule_id").asLong();
        assertEquals(1, s.path("pending").asInt());

        // 4. 待触发行快照了素材路径
        JsonNode states = fetch("/api/schedules/" + sid + "/states");
        assertEquals(1, states.path("states").size());
        assertEquals(wav, states.path("states").get(0).path("file_path").asText());

        // 5. 暂停 / 恢复
        sendEmpty("/api/system/pause");
        assertTrue(fetch("/api/system/status").path("paused").asBoolean());
        sendEmpty("/api/system/resume");
        assertFalse(fetch("/api/system/status").path("paused").asBoolean());

        // 6. ★ 界面回执路径：fire 只发 play，report 前不写 fired_at
        long stateId = states.path("states").get(0).path("id").asLong();
        send("/api/states/" + stateId + "/fire", Map.of());
        JsonNode pending = fetch("/api/schedules/" + sid + "/states");
        assertTrue(pending.path("states").get(0).path("fired_at").isNull(),
                "fire 之后、report 之前不能落库");

        // 7. 回执失败 -> result=failed，日志按 result 口径可查
        send("/api/states/" + stateId + "/report",
                Map.of("ok", false, "message", "界面播放失败"));
        JsonNode after = fetch("/api/schedules/" + sid + "/states");
        assertEquals("failed", after.path("states").get(0).path("result").asText());
        assertTrue(fetch("/api/logs?days=1&status=failed").size() >= 1);

        // 8. 事件可轮询
        JsonNode ev = fetch("/api/system/events?limit=100&since=0");
        assertTrue(ev.path("events").size() >= 3, "至少 play/failed + 控制事件");
        assertTrue(ev.path("cursor").asLong() > 0);
    }

    @Test
    void rejectInvalidLateSeconds() throws Exception {
        MvcResult r = mvc.perform(post("/api/settings/late-seconds")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("value", -1))))
                .andExpect(status().isOk()).andReturn();
        JsonNode n = json.readTree(r.getResponse().getContentAsString());
        assertFalse(n.path("success").asBoolean());
        assertTrue(n.path("message").asText().contains("late_seconds"));
    }

    /** 交付预演抓到的 bug：空库没有 late_seconds 这一行时不能 500。 */
    @Test
    void lateSecondsDefaultsWhenSettingMissing() throws Exception {
        JsonNode v = fetch("/api/settings/late-seconds");
        assertEquals(120, v.path("value").asInt(), "settings 表为空时应返回默认 120");
    }
}
