package com.ringing.exam.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ringing.exam.db.ScheduleDao;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** 考场终端接口回归：注册、心跳拉指令、未注册拒绝、列表、下线。 */
@SpringBootTest
@AutoConfigureMockMvc
class AgentApiTest {
    @Autowired MockMvc mvc;
    @Autowired ScheduleDao dao;
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void registerPollListOffline() throws Exception {
        String mid = "TEST-" + System.currentTimeMillis();

        // 未注册直接 poll 被拒
        mvc.perform(post("/api/agents/" + mid + "/poll").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(false));

        // 注册
        Map<String, Object> reg = new LinkedHashMap<>();
        reg.put("machine_id", mid); reg.put("name", "测试终端"); reg.put("room", "第9考场");
        mvc.perform(post("/api/agents/register").contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(reg)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));

        // 列表能看到且在线
        mvc.perform(get("/api/agents"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.machine_id == '" + mid + "')].status").value("online"));

        // poll 返回空指令列表
        mvc.perform(post("/api/agents/" + mid + "/poll").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.commands").isArray());

        // 主动下线
        mvc.perform(post("/api/agents/" + mid + "/offline"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));
        assertTrue(dao.listAgents().stream()
                .anyMatch(a -> mid.equals(a.get("machine_id")) && "offline".equals(a.get("status"))));
    }

    @Test
    void commandQueueIsAtomic() throws Exception {
        String mid = "Q-" + System.currentTimeMillis();
        dao.registerAgent(mid, "队列测试", "", "test");

        // 造一条真实待播行，state_id 有外键约束不能随便编
        long cid = dao.createCollection("队列测试集合-" + System.currentTimeMillis(), 120);
        dao.createNode(cid, 0, "队列节点", null, 80, 0, 1);
        long sid = dao.createSchedule(cid, "队列日程", "2030-01-01", "09:00:00");
        long stateId = dao.listPending(sid).get(0).id();
        String cmd = "{\"state_id\":" + stateId + ",\"node_title\":\"测试播报\"}";

        assertTrue(dao.enqueueCommand(stateId, mid, cmd));
        assertFalse(dao.enqueueCommand(stateId, mid, cmd), "同一 state_id 不能重复入队");

        var first = dao.pollCommands(mid, 5);
        assertEquals(1, first.size(), "第一次领取拿到指令");
        assertTrue(dao.pollCommands(mid, 5).isEmpty(), "已领取的指令不会被重复领取（delivered_at 原子）");
    }

    /**
     * 回归：agent 客户端按 data.commands 解包指令。
     * 早期 AgentMain 直读顶层 resp.commands，导致指令被标记 delivered 却永远不播放、不回执。
     * 这里锁定响应形状与指令字段，防止主机侧改动再次让客户端静默丢指令。
     */
    @Test
    void pollResponseShapeMatchesAgentClient() throws Exception {
        String mid = "SHAPE-" + System.currentTimeMillis();
        dao.registerAgent(mid, "结构测试", "", "test");
        long cid = dao.createCollection("结构测试集合-" + System.currentTimeMillis(), 60);
        dao.createNode(cid, 0, "结构节点", null, 80, 0, 1);
        long sid = dao.createSchedule(cid, "结构日程", "2030-01-01", "09:00:00");
        long stateId = dao.listPending(sid).get(0).id();
        dao.enqueueCommand(stateId, mid,
                "{\"state_id\":" + stateId + ",\"node_title\":\"结构播报\"," +
                "\"media_url\":\"http://localhost:8080/api/media/1/stream\"}");

        mvc.perform(post("/api/agents/" + mid + "/poll").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.commands.length()").value(1))
                .andExpect(jsonPath("$.commands").doesNotExist())
                .andExpect(jsonPath("$.data.commands[0].command_id").exists())
                .andExpect(jsonPath("$.data.commands[0].state_id").exists())
                .andExpect(jsonPath("$.data.commands[0].media_url")
                        .value("http://localhost:8080/api/media/1/stream"))
                .andExpect(jsonPath("$.data.commands[0].node_title").value("结构播报"));
    }
}
