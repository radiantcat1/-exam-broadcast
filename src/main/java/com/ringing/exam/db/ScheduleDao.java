package com.ringing.exam.db;

import com.ringing.exam.core.Clock;
import org.springframework.stereotype.Component;
import java.sql.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

@Component
public class ScheduleDao {
    public static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private final Db db;

    public ScheduleDao(Db db) { this.db = db; }

    private String nowStr() { return LocalDateTime.now().format(FMT); }

    /** sqlite-jdbc 在 autoCommit=false 时会自动 BEGIN，故全程保持 autoCommit=true，手工发 SQL 事务。 */
    private static void rollbackQuietly(Statement st) {
        try { st.execute("ROLLBACK"); } catch (Exception ignored) { }
    }

    private static long firstId(PreparedStatement ps) throws SQLException {
        try (ResultSet rs = ps.getGeneratedKeys()) {
            if (rs.next()) return rs.getLong(1);
        }
        throw new SQLException("未取得自增主键");
    }

    public long createCollection(String name, int durationMin) throws Exception {
        try (Connection c = db.open();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO subject_collections(name,duration_min) VALUES(?,?)",
                     Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, name); ps.setInt(2, durationMin);
            ps.executeUpdate();
            return firstId(ps);
        }
    }

    public long addMedia(String name, String filePath, int reviewed) throws Exception {
        try (Connection c = db.open();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO media_assets(name,source_type,file_path,reviewed) VALUES(?,?,?,?)",
                     Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, name); ps.setString(2, "file");
            ps.setString(3, filePath); ps.setInt(4, reviewed);
            ps.executeUpdate();
            return firstId(ps);
        }
    }

    public long createNode(long collectionId, int offsetSec, String title, Integer mediaId,
                           int volume, double fadeSec, int sortOrder) throws Exception {
        return createNode(collectionId, offsetSec, title, mediaId, volume, fadeSec, sortOrder, null);
    }

    /** machineId 为空=本机播放；非空=下发给对应考场终端。 */
    public long createNode(long collectionId, int offsetSec, String title, Integer mediaId,
                           int volume, double fadeSec, int sortOrder, String machineId) throws Exception {
        try (Connection c = db.open();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO timeline_nodes(collection_id,offset_sec,title,media_id," +
                     "volume,fade_sec,machine_id,sort_order) VALUES(?,?,?,?,?,?,?,?)",
                     Statement.RETURN_GENERATED_KEYS)) {
            ps.setLong(1, collectionId); ps.setInt(2, offsetSec); ps.setString(3, title);
            if (mediaId == null) ps.setNull(4, Types.INTEGER); else ps.setInt(4, mediaId);
            ps.setInt(5, volume); ps.setDouble(6, fadeSec);
            if (machineId == null || machineId.isBlank()) ps.setNull(7, Types.VARCHAR);
            else ps.setString(7, machineId.trim());
            ps.setInt(8, sortOrder);
            ps.executeUpdate();
            return firstId(ps);
        }
    }

    public long createSchedule(long collectionId, String title, String examDate,
                               String startTime) throws Exception {
        long sid;
        try (Connection c = db.open();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO schedules(collection_id,title,exam_date,start_time)" +
                     " VALUES(?,?,?,?)", Statement.RETURN_GENERATED_KEYS)) {
            ps.setLong(1, collectionId); ps.setString(2, title);
            ps.setString(3, examDate); ps.setString(4, startTime);
            ps.executeUpdate();
            sid = firstId(ps);
        }
        regeneratePending(sid);
        return sid;
    }

    /** 生成待触发行；已播过的历史不动。 */
    public int regeneratePending(long scheduleId) throws Exception {
        long collectionId; String examDate, startTime;
        try (Connection c = db.open();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT collection_id,exam_date,start_time FROM schedules WHERE id=?")) {
            ps.setLong(1, scheduleId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return 0;
                collectionId = rs.getLong("collection_id");
                examDate = rs.getString("exam_date");
                startTime = rs.getString("start_time");
            }
        }
        int count = 0;
        try (Connection c = db.open(); Statement st = c.createStatement()) {
            try {
                st.execute("BEGIN IMMEDIATE");
                st.executeUpdate("DELETE FROM schedule_node_state WHERE schedule_id=" +
                        scheduleId + " AND fired_at IS NULL");
                String sql = "INSERT OR IGNORE INTO schedule_node_state" +
                        "(schedule_id,node_id,offset_sec,planned_at,media_id,file_path," +
                        "volume,fade_sec,node_title,machine_id) VALUES(?,?,?,?,?,?,?,?,?,?)";
                try (PreparedStatement ps = c.prepareStatement(sql);
                     ResultSet rs = st.executeQuery(
                             "SELECT n.*, m.file_path AS media_path FROM timeline_nodes n " +
                             "LEFT JOIN media_assets m ON m.id=n.media_id " +
                             "WHERE n.collection_id=" + collectionId +
                             " AND n.enabled=1 ORDER BY n.offset_sec,n.sort_order,n.id")) {
                    while (rs.next()) {
                        int off = rs.getInt("offset_sec");
                        ps.setLong(1, scheduleId); ps.setLong(2, rs.getLong("id"));
                        ps.setInt(3, off); ps.setString(4, Clock.format(Clock.plannedAt(examDate, startTime, off)));
                        ps.setObject(5, rs.getObject("media_id"));
                        ps.setString(6, rs.getString("media_path"));
                        ps.setInt(7, rs.getInt("volume"));
                        ps.setDouble(8, rs.getDouble("fade_sec"));
                        ps.setString(9, rs.getString("title"));
                        ps.setString(10, rs.getString("machine_id"));
                        count += ps.executeUpdate();
                    }
                }
                st.execute("COMMIT");
            } catch (Exception e) {
                rollbackQuietly(st);
                throw e;
            }
        }
        return count;
    }

    /** ★ 原子占位：BEGIN IMMEDIATE 拿写锁，两个实例拿到不同行。 */
    public Optional<ScheduleState> claimNext(LocalDateTime now, String owner) throws Exception {
        String nowStr = now.format(FMT);
        try (Connection c = db.open(); Statement st = c.createStatement()) {
            try {
                st.execute("BEGIN IMMEDIATE");
                Optional<ScheduleState> hit = Optional.empty();
                String sql = "SELECT " + ScheduleState.SELECT_COLS +
                        " FROM schedule_node_state st JOIN schedules s ON s.id=st.schedule_id " +
                        "WHERE st.fired_at IS NULL AND st.claimed_at IS NULL " +
                        "AND st.planned_at <= ? ORDER BY st.planned_at,st.id LIMIT 1";
                try (PreparedStatement ps = c.prepareStatement(sql)) {
                    ps.setString(1, nowStr);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) hit = Optional.of(ScheduleState.from(rs));
                    }
                }
                if (hit.isPresent()) {
                    try (PreparedStatement ps = c.prepareStatement(
                            "UPDATE schedule_node_state SET claimed_at=?,claimed_by=? " +
                            "WHERE id=? AND fired_at IS NULL AND claimed_at IS NULL")) {
                        ps.setString(1, nowStr); ps.setString(2, owner);
                        ps.setLong(3, hit.get().id());
                        if (ps.executeUpdate() != 1) hit = Optional.empty();
                    }
                }
                st.execute("COMMIT");
                return hit;
            } catch (Exception e) {
                rollbackQuietly(st);
                throw e;
            }
        }
    }

    /** 只读预览，调度引擎不许用它做触发。 */
    public Optional<ScheduleState> nextPending(LocalDateTime now) throws Exception {
        String sql = "SELECT " + ScheduleState.SELECT_COLS +
                " FROM schedule_node_state st JOIN schedules s ON s.id=st.schedule_id " +
                "WHERE st.fired_at IS NULL AND st.claimed_at IS NULL AND st.planned_at <= ? " +
                "ORDER BY st.planned_at,st.id LIMIT 1";
        try (Connection c = db.open(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, now.format(FMT));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(ScheduleState.from(rs)) : Optional.empty();
            }
        }
    }

    public List<ScheduleState> listPending(long scheduleId) throws Exception {
        String sql = "SELECT " + ScheduleState.SELECT_COLS +
                " FROM schedule_node_state st JOIN schedules s ON s.id=st.schedule_id " +
                "WHERE st.schedule_id=? ORDER BY st.planned_at,st.id";
        List<ScheduleState> out = new ArrayList<>();
        try (Connection c = db.open(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setLong(1, scheduleId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) out.add(ScheduleState.from(rs));
            }
        }
        return out;
    }

    /** 按 state id 取单行，给「手动触发」用。 */
    public Optional<ScheduleState> getState(long stateId) throws Exception {
        String sql = "SELECT " + ScheduleState.SELECT_COLS +
                " FROM schedule_node_state st JOIN schedules s ON s.id=st.schedule_id " +
                "WHERE st.id=?";
        try (Connection c = db.open(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setLong(1, stateId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(ScheduleState.from(rs)) : Optional.empty();
            }
        }
    }

    /** 回执：fired_at 仍为 NULL 才写，重复回执不覆盖历史。 */
    public boolean reportResult(long stateId, String result, String message) throws Exception {
        try (Connection c = db.open(); Statement st = c.createStatement()) {
            try {
                st.execute("BEGIN IMMEDIATE");
                int n;
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE schedule_node_state SET fired_at=?,result=?,message=?,claimed_by=NULL " +
                        "WHERE id=? AND fired_at IS NULL")) {
                    ps.setString(1, nowStr());
                    ps.setString(2, result);
                    ps.setString(3, message == null ? "" : message);
                    ps.setLong(4, stateId);
                    n = ps.executeUpdate();
                }
                // 回执即完成对应终端指令：避免 G 屏「待处理指令数」虚高，
                // 也避免已完成的指令占着 state_id 唯一键影响后续重新下发。
                if (n == 1) {
                    try (PreparedStatement ps = c.prepareStatement(
                            "UPDATE agent_commands SET done_at=?,result=? " +
                            "WHERE state_id=? AND done_at IS NULL")) {
                        ps.setString(1, nowStr());
                        ps.setString(2, result);
                        ps.setLong(3, stateId);
                        ps.executeUpdate();
                    }
                }
                st.execute("COMMIT");
                return n == 1;
            } catch (Exception e) {
                rollbackQuietly(st);
                throw e;
            }
        }
    }

    /** 崩溃恢复：占位超时未回执的行放回队列。 */
    public int recoverStaleClaims(int timeoutSec) throws Exception {
        String cutoff = LocalDateTime.now().minusSeconds(timeoutSec).format(FMT);
        try (Connection c = db.open(); Statement st = c.createStatement()) {
            try {
                st.execute("BEGIN IMMEDIATE");
                int n;
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE schedule_node_state SET claimed_at=NULL,claimed_by=NULL " +
                        "WHERE fired_at IS NULL AND claimed_at IS NOT NULL AND claimed_at < ?")) {
                    ps.setString(1, cutoff);
                    n = ps.executeUpdate();
                }
                st.execute("COMMIT");
                return n;
            } catch (Exception e) {
                rollbackQuietly(st);
                throw e;
            }
        }
    }

    public void setPaused(boolean paused) throws Exception { setSetting("paused", paused ? "1" : "0"); }
    public boolean isPaused() throws Exception { return "1".equals(getSetting("paused")); }

    public String getSetting(String key) throws Exception {
        try (Connection c = db.open();
             PreparedStatement ps = c.prepareStatement("SELECT value FROM settings WHERE key=?")) {
            ps.setString(1, key);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? rs.getString(1) : null; }
        }
    }

    public void setSetting(String key, String value) throws Exception {
        try (Connection c = db.open();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO settings(key,value) VALUES(?,?) " +
                     "ON CONFLICT(key) DO UPDATE SET value=excluded.value")) {
            ps.setString(1, key); ps.setString(2, value); ps.executeUpdate();
        }
    }

    public void addLog(String level, String category, String summary, String detail,
                       Long scheduleId, String result) throws Exception {
        try (Connection c = db.open();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO operation_logs(level,category,summary,detail,schedule_id,result)" +
                     " VALUES(?,?,?,?,?,?)")) {
            ps.setString(1, level); ps.setString(2, category);
            ps.setString(3, summary); ps.setString(4, detail == null ? "" : detail);
            if (scheduleId == null) ps.setNull(5, Types.INTEGER); else ps.setLong(5, scheduleId);
            ps.setString(6, result); ps.executeUpdate();
        }
    }

    // ---------------- 考场终端 agent ----------------

    /** 注册/更新终端。重连同名机器直接覆盖信息并置 online。 */
    public void registerAgent(String machineId, String name, String room, String version) throws Exception {
        try (Connection c = db.open();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO agents(machine_id,name,room,last_seen,status,version)" +
                     " VALUES(?,?,?,?,'online',?) ON CONFLICT(machine_id) DO UPDATE SET" +
                     " name=excluded.name, room=excluded.room, last_seen=excluded.last_seen," +
                     " status='online', version=excluded.version")) {
            ps.setString(1, machineId); ps.setString(2, name == null ? "" : name);
            ps.setString(3, room == null ? "" : room); ps.setString(4, nowStr());
            ps.setString(5, version == null ? "" : version);
            ps.executeUpdate();
        }
    }

    /** 心跳：刷新 last_seen 并置 online。返回 false=该机器未注册过。 */
    public boolean heartbeat(String machineId) throws Exception {
        try (Connection c = db.open();
             PreparedStatement ps = c.prepareStatement(
                     "UPDATE agents SET last_seen=?,status='online' WHERE machine_id=?")) {
            ps.setString(1, nowStr()); ps.setString(2, machineId);
            return ps.executeUpdate() == 1;
        }
    }

    /** agent 主动下线。 */
    public void markAgentOffline(String machineId) throws Exception {
        try (Connection c = db.open();
             PreparedStatement ps = c.prepareStatement(
                     "UPDATE agents SET status='offline' WHERE machine_id=?")) {
            ps.setString(1, machineId);
            ps.executeUpdate();
        }
    }

    /** 心跳超时置 offline，返回转离线数量。 */
    public int markAgentsOffline(int timeoutSec) throws Exception {
        String cutoff = LocalDateTime.now().minusSeconds(timeoutSec).format(FMT);
        try (Connection c = db.open();
             PreparedStatement ps = c.prepareStatement(
                     "UPDATE agents SET status='offline' WHERE status='online' AND last_seen < ?")) {
            ps.setString(1, cutoff);
            return ps.executeUpdate();
        }
    }

    /** G 屏：终端列表 + 待播/在播统计。 */
    public java.util.List<java.util.Map<String, Object>> listAgents() throws Exception {
        return query("SELECT a.*," +
                " (SELECT count(*) FROM agent_commands c WHERE c.machine_id=a.machine_id" +
                "  AND c.done_at IS NULL) AS pending_cmds," +
                " (SELECT c.command FROM agent_commands c WHERE c.machine_id=a.machine_id" +
                "  AND c.done_at IS NULL ORDER BY c.id DESC LIMIT 1) AS current_cmd" +
                " FROM agents a ORDER BY a.machine_id");
    }

    /** 占位后下发指令：state_id 唯一，重复调用不重复下发。 */
    public boolean enqueueCommand(long stateId, String machineId, String commandJson) throws Exception {
        try (Connection c = db.open();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT OR IGNORE INTO agent_commands(state_id,machine_id,command)" +
                     " VALUES(?,?,?)")) {
            ps.setLong(1, stateId); ps.setString(2, machineId); ps.setString(3, commandJson);
            return ps.executeUpdate() == 1;
        }
    }

    /**
     * agent 拉指令：原子领取未 delivered 的指令（BEGIN IMMEDIATE 防多实例重复领）。
     * 领取即标记 delivered_at；真正结果靠 agent 调 reportResult 回执。
     */
    public java.util.List<java.util.Map<String, Object>> pollCommands(String machineId, int limit) throws Exception {
        java.util.List<java.util.Map<String, Object>> out = new ArrayList<>();
        try (Connection c = db.open(); Statement st = c.createStatement()) {
            try {
                st.execute("BEGIN IMMEDIATE");
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT id,state_id,command FROM agent_commands" +
                        " WHERE machine_id=? AND delivered_at IS NULL AND done_at IS NULL" +
                        " ORDER BY id LIMIT ?")) {
                    ps.setString(1, machineId); ps.setInt(2, limit);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            java.util.Map<String, Object> m = new java.util.LinkedHashMap<>();
                            m.put("id", rs.getLong("id"));
                            m.put("state_id", rs.getLong("state_id"));
                            m.put("command", rs.getString("command"));
                            out.add(m);
                        }
                    }
                }
                if (!out.isEmpty()) {
                    try (PreparedStatement ps = c.prepareStatement(
                            "UPDATE agent_commands SET delivered_at=? WHERE id=?")) {
                        for (java.util.Map<String, Object> m : out) {
                            ps.setString(1, nowStr());
                            ps.setLong(2, ((Number) m.get("id")).longValue());
                            ps.addBatch();
                        }
                        ps.executeBatch();
                    }
                }
                st.execute("COMMIT");
                return out;
            } catch (Exception e) {
                rollbackQuietly(st);
                throw e;
            }
        }
    }

    /** agent 播完标记指令完成（结果仍以 state 表回执为准）。 */
    public boolean finishCommand(long commandId, String result) throws Exception {
        try (Connection c = db.open();
             PreparedStatement ps = c.prepareStatement(
                     "UPDATE agent_commands SET done_at=?,result=? WHERE id=? AND done_at IS NULL")) {
            ps.setString(1, nowStr()); ps.setString(2, result); ps.setLong(3, commandId);
            return ps.executeUpdate() == 1;
        }
    }

    /** 调度兜底：占位超时且指令未完成的行放回队列（与 recoverStaleClaims 配套）。 */
    public int recoverStaleCommands(int timeoutSec) throws Exception {
        String cutoff = LocalDateTime.now().minusSeconds(timeoutSec).format(FMT);
        try (Connection c = db.open(); Statement st = c.createStatement()) {
            try {
                st.execute("BEGIN IMMEDIATE");
                int n;
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE agent_commands SET done_at=?,result='timeout'" +
                        " WHERE done_at IS NULL AND delivered_at IS NOT NULL AND delivered_at < ?")) {
                    ps.setString(1, nowStr()); ps.setString(2, cutoff);
                    n = ps.executeUpdate();
                }
                st.execute("COMMIT");
                return n;
            } catch (Exception e) {
                rollbackQuietly(st);
                throw e;
            }
        }
    }

    // ---------------- 界面查询（HTTP 层的数据来源） ----------------

    /** 把查询结果逐列转成 Map，字段名即列名，前端直接按列名取。 */
    private static java.util.List<java.util.Map<String, Object>> maps(ResultSet rs) throws SQLException {
        java.util.List<java.util.Map<String, Object>> out = new ArrayList<>();
        ResultSetMetaData md = rs.getMetaData();
        int n = md.getColumnCount();
        while (rs.next()) {
            java.util.Map<String, Object> row = new java.util.LinkedHashMap<>();
            for (int i = 1; i <= n; i++) row.put(md.getColumnLabel(i), rs.getObject(i));
            out.add(row);
        }
        return out;
    }

    private java.util.List<java.util.Map<String, Object>> query(String sql, Object... args) throws Exception {
        try (Connection c = db.open(); PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) ps.setObject(i + 1, args[i]);
            try (ResultSet rs = ps.executeQuery()) { return maps(rs); }
        }
    }

    public java.util.List<java.util.Map<String, Object>> listCollections() throws Exception {
        return query("SELECT * FROM subject_collections ORDER BY id");
    }

    public java.util.List<java.util.Map<String, Object>> listSchedules() throws Exception {
        return query("SELECT s.*, c.name AS collection_name," +
                " (SELECT count(*) FROM schedule_node_state st WHERE st.schedule_id=s.id) AS node_count" +
                " FROM schedules s LEFT JOIN subject_collections c ON c.id=s.collection_id" +
                " ORDER BY s.exam_date,s.start_time,s.id");
    }

    public java.util.List<java.util.Map<String, Object>> listMedia() throws Exception {
        return query("SELECT * FROM media_assets ORDER BY id");
    }

    public java.util.List<java.util.Map<String, Object>> listNodes(long collectionId) throws Exception {
        return query("SELECT n.*, m.name AS media_name FROM timeline_nodes n" +
                " LEFT JOIN media_assets m ON m.id=n.media_id" +
                " WHERE n.collection_id=? ORDER BY n.offset_sec,n.sort_order,n.id", collectionId);
    }

    /** 全部启用节点，供开机自检核对素材。 */
    public java.util.List<java.util.Map<String, Object>> listAllNodes() throws Exception {
        return query("SELECT n.*, m.name AS media_name, m.reviewed AS media_reviewed," +
                " m.file_path AS media_path FROM timeline_nodes n" +
                " LEFT JOIN media_assets m ON m.id=n.media_id" +
                " WHERE n.enabled=1 ORDER BY n.collection_id,n.offset_sec,n.sort_order,n.id");
    }

    /** 只登记「已审核」且文件存在的素材为可用，避免无声却记 success。 */
    public java.util.List<java.util.Map<String, Object>> listApprovedMedia() throws Exception {
        return query("SELECT * FROM media_assets WHERE reviewed=1 AND file_path<>'' ORDER BY id");
    }

    public int approveMedia(long mediaId, boolean approved) throws Exception {
        try (Connection c = db.open(); PreparedStatement ps = c.prepareStatement(
                "UPDATE media_assets SET reviewed=? WHERE id=?")) {
            ps.setInt(1, approved ? 1 : 0); ps.setLong(2, mediaId);
            return ps.executeUpdate();
        }
    }

    /** status 按 result 口径：all/success/failed/skipped/manual。 */
    public java.util.List<java.util.Map<String, Object>> listLogs(int days, String status) throws Exception {
        String sql = "SELECT * FROM operation_logs WHERE happened_at >= ?";
        if (status != null && !status.isBlank() && !"all".equalsIgnoreCase(status)) {
            sql += " AND result=?";
        }
        sql += " ORDER BY id DESC LIMIT 500";
        String since = LocalDateTime.now().minusDays(days).format(FMT);
        if (status != null && !status.isBlank() && !"all".equalsIgnoreCase(status)) {
            return query(sql, since, status);
        }
        return query(sql, since);
    }
}
