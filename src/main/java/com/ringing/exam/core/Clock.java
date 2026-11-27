package com.ringing.exam.core;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;

/** 全项目唯一的时间换算入口。排程用系统时间，tick 节拍用单调时钟。 */
public final class Clock {
    public static final String FMT_PATTERN = "yyyy-MM-dd HH:mm:ss";
    public static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern(FMT_PATTERN);

    private Clock() { }

    /** -2700 -> "T-45:00"；0 -> "0"；7200 -> "T+120:00"。 */
    public static String offsetToText(int offsetSec) {
        if (offsetSec == 0) return "0";
        String sign = offsetSec < 0 ? "-" : "+";
        int abs = Math.abs(offsetSec);
        return String.format("T%s%02d:%02d", sign, abs / 60, abs % 60);
    }

    /** offsetToText 的反操作。解析不了返回 null，不抛异常。 */
    public static Integer textToOffset(String text) {
        if (text == null) return null;
        String t = text.trim().replace(" ", "");
        if (t.equals("0") || t.equals("00:00") || t.equalsIgnoreCase("T+0:00")
                || t.equalsIgnoreCase("T-0:00")) return 0;
        if (t.isEmpty() || Character.toUpperCase(t.charAt(0)) != 'T') return null;
        String body = t.substring(1);
        int sign = body.startsWith("-") ? -1 : 1;
        if (body.startsWith("+") || body.startsWith("-")) body = body.substring(1);
        String[] parts = body.split(":");
        if (parts.length != 2) return null;
        try {
            return sign * (Integer.parseInt(parts[0]) * 60 + Integer.parseInt(parts[1]));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** "15:00" -> 54000，"15:00:30" -> 54030。 */
    public static int timeToSec(String hhmm) {
        String[] p = String.valueOf(hhmm).split(":");
        int h = Integer.parseInt(p[0]);
        int m = p.length > 1 ? Integer.parseInt(p[1]) : 0;
        int s = p.length > 2 ? Integer.parseInt(p[2]) : 0;
        return h * 3600 + m * 60 + s;
    }

    /** 开考时刻 + 相对偏移 -> 绝对时刻，负数自然跨到前一天。 */
    public static LocalDateTime plannedAt(String examDate, String startTime, int offsetSec) {
        return LocalDate.parse(examDate).atStartOfDay()
                .plusSeconds(timeToSec(startTime) + offsetSec);
    }

    public static String nowStr() { return LocalDateTime.now().format(FMT); }

    public static String format(LocalDateTime dt) { return dt.format(FMT); }

    public static LocalDateTime parseDt(String s) throws DateTimeParseException {
        return LocalDateTime.parse(String.valueOf(s), FMT);
    }

    /** 单调时钟毫秒，只算 tick 间隔，系统时间被改也不受影响。 */
    public static long monotonicMs() { return System.nanoTime() / 1_000_000L; }

    /**
     * 系统时间跳变检测。返回 "forward" / "backward" / null。
     * forward  = 时间被往后调，可能一次性触发一堆节点；
     * backward = 时间被往前调，节点会停摆到时间追上。
     */
    public static String checkTimeJump(LocalDateTime now, LocalDateTime last, int thresholdSec) {
        if (last == null) return null;
        long delta = java.time.Duration.between(last, now).getSeconds();
        if (delta > thresholdSec) return "forward";
        if (delta < -thresholdSec) return "backward";
        return null;
    }
}
