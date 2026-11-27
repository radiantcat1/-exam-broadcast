package com.ringing.exam.web;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ringing.exam.db.ScheduleDao;
import com.ringing.exam.core.Scheduler;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 考场终端（agent）接口：注册、心跳、拉指令、列终端。
 * agent 只认 HTTP URL 下载素材，不用本机的绝对路径。
 */
@RestController
@RequestMapping("/api/agents")
public class AgentController {
    private final ScheduleDao dao;
    private final Scheduler scheduler;

    public AgentController(ScheduleDao dao, Scheduler scheduler) {
        this.dao = dao;
        this.scheduler = scheduler;
    }

    /** 终端开机注册（重复注册覆盖信息并置 online）。 */
    @PostMapping("/register")
    public ApiResponse register(@RequestBody Map<String, Object> body) throws Exception {
        String machineId = body.get("machine_id") == null ? "" : String.valueOf(body.get("machine_id")).trim();
        if (machineId.isEmpty()) return ApiResponse.fail("machine_id 不能为空");
        String name = body.get("name") == null ? "" : String.valueOf(body.get("name"));
        String room = body.get("room") == null ? "" : String.valueOf(body.get("room"));
        String version = body.get("version") == null ? "" : String.valueOf(body.get("version"));
        dao.registerAgent(machineId, name, room, version);
        dao.addLog("info", "agent", "终端上线：" + machineId + (room.isEmpty() ? "" : "（" + room + "）"),
                null, null, null);
        return ApiResponse.ok(Map.of("machine_id", machineId, "server_time",
                java.time.LocalDateTime.now().format(ScheduleDao.FMT)));
    }

    /** 心跳：返回新指令，agent 一次请求完成「保活 + 拉活」。 */
    @PostMapping("/{machineId}/poll")
    public ApiResponse poll(@PathVariable String machineId,
                            @RequestBody(required = false) Map<String, Object> body) throws Exception {
        if (!dao.heartbeat(machineId)) {
            return ApiResponse.fail("终端未注册：" + machineId + "，请先调用 /register");
        }
        int limit = 5;
        if (body != null && body.get("limit") instanceof Number n) {
            limit = Math.max(1, Math.min(20, n.intValue()));
        }
        List<Map<String, Object>> commands = new ArrayList<>();
        for (Map<String, Object> row : dao.pollCommands(machineId, limit)) {
            Map<String, Object> cmd;
            try {
                cmd = parseCommand(String.valueOf(row.get("command")));
            } catch (Exception e) {
                // 坏指令不丢：直接标完成并告警，避免 agent 反复拉到同一条
                dao.finishCommand(((Number) row.get("id")).longValue(), "bad_command");
                dao.addLog("error", "agent", "终端指令解析失败 state_id=" + row.get("state_id"),
                        e.getMessage(), null, "failed");
                continue;
            }
            cmd.put("command_id", row.get("id"));
            cmd.put("state_id", row.get("state_id"));
            commands.add(cmd);
        }
        dao.markAgentsOffline(30);
        return ApiResponse.ok(Map.of("commands", commands,
                "now", java.time.LocalDateTime.now().format(ScheduleDao.FMT)));
    }

    /** 终端列表（G 屏）。 */
    @GetMapping
    public ApiResponse list() throws Exception {
        dao.markAgentsOffline(30);
        return ApiResponse.ok(dao.listAgents());
    }

    /** agent 主动下线（关机脚本可调用；不调也会心跳超时自动 offline）。 */
    @PostMapping("/{machineId}/offline")
    public ApiResponse offline(@PathVariable String machineId) throws Exception {
        dao.markAgentOffline(machineId);
        return ApiResponse.ok();
    }

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static Map<String, Object> parseCommand(String json) throws Exception {
        return MAPPER.readValue(json, new TypeReference<Map<String, Object>>() { });
    }
}
