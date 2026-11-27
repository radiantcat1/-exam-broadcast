package com.ringing.exam.db;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.sql.ResultSet;
import java.sql.SQLException;

/**
 * 待触发行。Java 内部用 camelCase，JSON 输出统一 snake_case（与数据库列名、事件 payload 一致）。
 */
public record ScheduleState(
        long id,
        @JsonProperty("schedule_id") long scheduleId,
        @JsonProperty("node_id") long nodeId,
        @JsonProperty("offset_sec") int offsetSec,
        @JsonProperty("planned_at") String plannedAt,
        @JsonProperty("fired_at") String firedAt,
        String result, String message,
        @JsonProperty("claimed_at") String claimedAt,
        @JsonProperty("claimed_by") String claimedBy,
        @JsonProperty("media_id") Integer mediaId,
        @JsonProperty("file_path") String filePath,
        int volume,
        @JsonProperty("fade_sec") double fadeSec,
        @JsonProperty("node_title") String nodeTitle,
        @JsonProperty("machine_id") String machineId,
        @JsonProperty("schedule_title") String scheduleTitle,
        @JsonProperty("exam_date") String examDate,
        @JsonProperty("start_time") String startTime) {

    static final String SELECT_COLS = """
            st.id AS id, st.schedule_id AS scheduleId, st.node_id AS nodeId,
            st.offset_sec AS offsetSec, st.planned_at AS plannedAt,
            st.fired_at AS firedAt, st.result AS result, st.message AS message,
            st.claimed_at AS claimedAt, st.claimed_by AS claimedBy,
            st.media_id AS mediaId, st.file_path AS filePath,
            st.volume AS volume, st.fade_sec AS fadeSec, st.node_title AS nodeTitle,
            st.machine_id AS machineId,
            s.title AS scheduleTitle, s.exam_date AS examDate, s.start_time AS startTime
            """;

    static ScheduleState from(ResultSet rs) throws SQLException {
        long mid = rs.getLong("mediaId");
        Integer mediaId = rs.wasNull() ? null : (int) mid;
        return new ScheduleState(
                rs.getLong("id"), rs.getLong("scheduleId"), rs.getLong("nodeId"),
                rs.getInt("offsetSec"), rs.getString("plannedAt"), rs.getString("firedAt"),
                rs.getString("result"), rs.getString("message"), rs.getString("claimedAt"),
                rs.getString("claimedBy"), mediaId, rs.getString("filePath"),
                rs.getInt("volume"), rs.getDouble("fadeSec"), rs.getString("nodeTitle"),
                rs.getString("machineId"),
                rs.getString("scheduleTitle"), rs.getString("examDate"), rs.getString("startTime"));
    }
}
