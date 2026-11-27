package com.ringing.exam.preflight;

import com.ringing.exam.db.ScheduleDao;
import org.springframework.stereotype.Service;

import java.io.File;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 开机自检门禁：四项全勾才允许进入待命。
 * 自动检查给「建议结果」，人工勾选才是最终确认——考试当天不能只靠程序判断。
 */
@Service
public class PreflightService {
    private final ScheduleDao dao;
    /** 人工勾选状态。进程内保存：重启后必须重新确认，防止带着旧确认上场。 */
    private final Map<String, Boolean> acks = new ConcurrentHashMap<>();

    public static final List<String> ITEMS = List.of("time", "media", "schedule", "drill_mode");

    public PreflightService(ScheduleDao dao) { this.dao = dao; }

    /** 每项：key/label/autoOk/detail/人工是否已勾。 */
    public List<Map<String, Object>> checks() throws Exception {
        List<Map<String, Object>> out = new ArrayList<>();
        out.add(item("time", "① 核对系统时间", timeOk(), timeDetail(),
                "已与标准时间核对（年/月/日/时分秒）"));
        out.add(item("media", "② 逐条试听素材", mediaOk(), mediaDetail(),
                "已逐条试听，音量与内容正确"));
        out.add(item("schedule", "③ 确认今日日程", scheduleOk(), scheduleDetail(),
                "已核对开考时间与节点时间轴"));
        out.add(item("drill_mode", "④ 确认直播播报模式", drillModeOk(), drillModeDetail(),
                "已确认进入直播播报模式（非演练配置）"));
        return out;
    }

    private Map<String, Object> item(String key, String label, boolean autoOk,
                                     String detail, String hint) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("key", key);
        m.put("label", label);
        m.put("auto_ok", autoOk);
        m.put("detail", detail);
        m.put("hint", hint);
        m.put("acknowledged", Boolean.TRUE.equals(acks.get(key)));
        return m;
    }

    /** 全勾才 ready。自动检查没过的项，勾了也不算。 */
    public boolean isReady() throws Exception {
        for (Map<String, Object> c : checks()) {
            if (!Boolean.TRUE.equals(c.get("auto_ok")) || !Boolean.TRUE.equals(c.get("acknowledged"))) {
                return false;
            }
        }
        return true;
    }

    public void acknowledge(String key, boolean value) {
        if (ITEMS.contains(key)) {
            if (value) acks.put(key, true); else acks.remove(key);
        }
    }

    public void reset() { acks.clear(); }

    // ---------------- 四项自动检查 ----------------

    private boolean timeOk() {
        int year = java.time.LocalDateTime.now().getYear();
        return year >= 2020 && year <= 2100;   // 离线设备无法对 NTP，只做兜底范围校验
    }

    private String timeDetail() {
        return java.time.LocalDateTime.now().format(
                java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
    }

    private boolean mediaOk() throws Exception {
        for (Map<String, Object> n : dao.listAllNodes()) {
            if (n.get("media_id") == null) return false;                  // 节点没配素材
            if (!"1".equals(String.valueOf(n.get("media_reviewed")))) return false; // 未审核
        }
        return true;
    }

    private String mediaDetail() throws Exception {
        var nodes = dao.listAllNodes();
        int bad = 0;
        for (Map<String, Object> n : nodes) {
            Object mid = n.get("media_id");
            String path = n.get("media_path") == null ? "" : String.valueOf(n.get("media_path"));
            boolean ok = mid != null && "1".equals(String.valueOf(n.get("media_reviewed")))
                    && !path.isBlank() && new File(path).exists();
            if (!ok) bad++;
        }
        return "启用节点 " + nodes.size() + " 条，异常 " + bad + " 条（缺素材/未审核/文件不存在）";
    }

    private boolean scheduleOk() throws Exception {
        var list = dao.listSchedules();
        if (list.isEmpty()) return false;
        for (Map<String, Object> s : list) {
            String date = String.valueOf(s.get("exam_date"));
            if (date.compareTo(LocalDate.now().toString()) >= 0) return true;
        }
        return false;
    }

    private String scheduleDetail() throws Exception {
        var list = dao.listSchedules();
        if (list.isEmpty()) return "无日程，请先建立今日日程";
        Map<String, Object> s = list.get(0);
        return "日程「" + s.get("title") + "」" + s.get("exam_date") + " " + s.get("start_time")
                + "，节点 " + s.get("node_count") + " 条";
    }

    private boolean drillModeOk() throws Exception {
        String late = dao.getSetting("late_seconds");
        boolean lateSafe = late == null || parseIntOr(late, Integer.MAX_VALUE) >= 120;
        return lateSafe && !"1".equals(dao.getSetting("drill_mode"));
    }

    private String drillModeDetail() throws Exception {
        String late = dao.getSetting("late_seconds");
        String drill = dao.getSetting("drill_mode");
        return "late_seconds=" + (late == null ? "默认120" : late)
                + "，drill_mode=" + (drill == null ? "0" : drill)
                + "（" + (drillModeOk() ? "符合直播播报要求" : "仍是演练配置，请恢复正式参数") + "）";
    }

    private static int parseIntOr(String s, int fallback) {
        try { return Integer.parseInt(s); } catch (Exception e) { return fallback; }
    }
}
