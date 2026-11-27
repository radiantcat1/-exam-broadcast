package com.ringing.exam.core;

import com.ringing.exam.db.Db;
import com.ringing.exam.db.ScheduleDao;
import com.ringing.exam.db.ScheduleState;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

class SchedulerTest {
    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private Path dir;
    private ScheduleDao dao;
    private List<String> events;

    @BeforeEach
    void setUp() throws Exception {
        dir = Files.createTempDirectory("ringing-sched-");
        Db db = new Db(dir.resolve("test.db").toString());
        db.initSchema();
        dao = new ScheduleDao(db);
        events = new CopyOnWriteArrayList<>();
    }

    private Scheduler.Listener collector() {
        return (kind, payload) -> events.add(kind);
    }

    /** 造一条 secondsAgo 秒前到点的节点，返回 schedule id。 */
    private long node(int secondsAgo, boolean withMedia) throws Exception {
        long cid = dao.createCollection("语文", 120);
        Integer mid = null;
        if (withMedia) {
            String wav = dir.resolve("beep.wav").toString();
            assertTrue(MediaGenerator.makeToneWav(wav, 0.2, 880));
            mid = (int) dao.addMedia("提示音", wav, 1);
        }
        dao.createNode(cid, 0, "到点节点", mid, 80, 0, 1);
        String when = LocalDateTime.now().minusSeconds(secondsAgo).format(FMT);
        return dao.createSchedule(cid, "演示日程", when.substring(0, 10), when.substring(11));
    }

    private long pendingCount(long sid) throws Exception {
        return dao.listPending(sid).stream().filter(x -> x.firedAt() == null).count();
    }

    /** P0：暂停期间节点保持 pending，恢复后发 play，且回执前不落库。 */
    @Test
    void pauseKeepsNodePendingUntilResumed() throws Exception {
        long sid = node(2, true);
        Scheduler s = new Scheduler(dao, (Scheduler.Player) null, collector(), dir.resolve("pause.lock"));

        s.pause();
        s.tick();
        assertEquals(1, pendingCount(sid), "暂停时不能占位");
        assertFalse(events.contains("play"));

        s.resume();
        s.tick();
        assertTrue(events.contains("play"), "恢复后应发 play 事件");
        assertEquals(1, pendingCount(sid), "★ 界面路径在回执前不能写 fired_at");
    }

    /** P0：缺素材直接 failed，不发 play、不记 success。 */
    @Test
    void missingMediaMarkedFailed() throws Exception {
        long sid = node(2, false);
        Scheduler s = new Scheduler(dao, (Scheduler.Player) null, collector(), dir.resolve("media.lock"));

        s.tick();

        assertTrue(events.contains("failed"));
        assertFalse(events.contains("play"), "缺素材不该让人去播");
        assertEquals("failed", dao.listPending(sid).get(0).result());
    }

    /** P0：界面路径失败只靠 report_result 落库，回执前状态未定。 */
    @Test
    void failureOnlyWrittenOnReport() throws Exception {
        long sid = node(2, true);
        Scheduler s = new Scheduler(dao, (Scheduler.Player) null, collector(), dir.resolve("report.lock"));

        s.tick();
        ScheduleState row = dao.listPending(sid).get(0);
        assertNull(row.firedAt());
        assertNull(row.result(), "未回执的结果必须是 NULL，不能默认 success");

        assertTrue(s.reportResult(row.id(), false, "坏文件"));
        row = dao.listPending(sid).get(0);
        assertEquals("failed", row.result());
        assertNotNull(row.firedAt());
        assertTrue(events.contains("failed"));

        assertFalse(s.reportResult(row.id(), true, "重复回执"), "重复回执不能覆盖历史");
    }

    /** 迟到超过阈值记 skipped，不补播。 */
    @Test
    void tooLateMarkedSkipped() throws Exception {
        long sid = node(300, true);
        Scheduler s = new Scheduler(dao, (Scheduler.Player) null, collector(), dir.resolve("late.lock"));

        s.tick();

        assertTrue(events.contains("skipped"));
        assertEquals("skipped", dao.listPending(sid).get(0).result());
    }

    /** 后端直连路径：播放结束回调后自动回执为 success。 */
    @Test
    void embeddedPlayerWritesResultOnCallback() throws Exception {
        long sid = node(2, true);
        Scheduler.Player fake = (wav, vol, fade, prio, done) -> {
            done.accept(true, null);   // 开始
            done.accept(false, null);  // 播完
            return true;
        };
        Scheduler s = new Scheduler(dao, fake, collector(), dir.resolve("play.lock"));

        s.tick();

        ScheduleState row = dao.listPending(sid).get(0);
        assertNotNull(row.firedAt());
        assertEquals("success", row.result());
        assertTrue(events.contains("play"));
    }

    /** 远程节点：占位后下发给 agent，不调本机 player，不预写 fired_at。 */
    @Test
    void remoteNodeEnqueuesCommandWithoutLocalPlay() throws Exception {
        long cid = dao.createCollection("远程", 120);
        String wav = dir.resolve("remote.wav").toString();
        assertTrue(MediaGenerator.makeToneWav(wav, 0.2, 880));
        int mid = (int) dao.addMedia("提示音", wav, 1);
        dao.createNode(cid, 0, "远程播报", mid, 80, 0, 1, "A01");
        String when = LocalDateTime.now().minusSeconds(2).format(FMT);
        long sid = dao.createSchedule(cid, "远程日程", when.substring(0, 10), when.substring(11));

        boolean[] localPlayed = {false};
        Scheduler.Player fake = (w2, v, f, p, done) -> { localPlayed[0] = true; return true; };
        Scheduler s = new Scheduler(dao, fake, collector(), dir.resolve("remote.lock"));
        s.setBaseUrl("http://host:8080");

        s.tick();

        assertFalse(localPlayed[0], "远程节点不调用本机播放器");
        ScheduleState row = dao.listPending(sid).get(0);
        assertNull(row.firedAt(), "未回执前不落结果");
        assertNotNull(row.claimedAt(), "已占位");
        var cmds = dao.pollCommands("A01", 5);
        assertEquals(1, cmds.size(), "指令下发到 A01");
        String cmd = String.valueOf(cmds.get(0).get("command"));
        assertTrue(cmd.contains("http://host:8080/api/media/" + mid + "/stream"), "指令含素材下载 URL");
        assertTrue(cmd.contains("remote"), "指令含 machine_id");
    }

    /** 进程单例锁：第二个实例起不来，第一个释放后可以起。 */
    @Test
    void onlyOneInstanceCanStart() throws Exception {
        Path lock = dir.resolve("instance.lock");
        Scheduler s1 = new Scheduler(dao, (Scheduler.Player) null, collector(), lock);
        Scheduler s2 = new Scheduler(dao, (Scheduler.Player) null, collector(), lock);

        s1.start();
        assertTrue(s1.isRunning());
        assertThrows(IllegalStateException.class, s2::start, "第二个实例必须被文件锁挡住");

        s1.stop();
        assertFalse(s1.isRunning());
        assertDoesNotThrow(s2::start, "锁释放后第二个实例应能启动");
        s2.stop();
    }

    /** 系统时间被往前调超过阈值：本拍不占位，发 time_jump 告警。 */
    @Test
    void timeJumpBlocksClaim() throws Exception {
        long sid = node(2, true);
        Scheduler s = new Scheduler(dao, (Scheduler.Player) null, collector(), dir.resolve("jump.lock"));

        s.tick();  // 第一拍建立基准，发 play 但没回执
        events.clear();
        java.lang.reflect.Field f = Scheduler.class.getDeclaredField("lastNow");
        f.setAccessible(true);
        f.set(s, LocalDateTime.now().plusMinutes(2));

        s.tick();

        assertTrue(events.contains("time_jump"));
        assertFalse(events.contains("play"), "时间跳变时这一拍不能占位");
        assertEquals(1, pendingCount(sid));
    }

    /** 手动跳过 / 应急广播不碰已触发节点，不产生重复记账。 */
    @Test
    void skipAndEmergencyDoNotTouchFiredRows() throws Exception {
        long sid = node(2, true);
        Scheduler s = new Scheduler(dao, (Scheduler.Player) null, collector(), dir.resolve("manual.lock"));
        s.tick();
        long stateId = dao.listPending(sid).get(0).id();

        s.skip(stateId);
        ScheduleState skipped = dao.listPending(sid).get(0);
        assertEquals("skipped", skipped.result());
        assertNotNull(skipped.firedAt(), "skip 后应写入 fired_at");
        assertEquals(0, pendingCount(sid), "skip 后不再是待触发行");

        events.clear();
        s.emergency(dir.resolve("beep.wav").toString());
        assertTrue(events.contains("emergency"));
        assertEquals(0, pendingCount(sid), "应急广播不能改动已触发行");
    }
}
