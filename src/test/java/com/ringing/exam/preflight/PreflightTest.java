package com.ringing.exam.preflight;

import com.ringing.exam.core.MediaGenerator;
import com.ringing.exam.db.Db;
import com.ringing.exam.db.ScheduleDao;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class PreflightTest {
    private Path dir;
    private ScheduleDao dao;
    private PreflightService preflight;

    @BeforeEach
    void setUp() throws Exception {
        dir = Files.createTempDirectory("ringing-preflight-");
        Db db = new Db(dir.resolve("test.db").toString());
        db.initSchema();
        dao = new ScheduleDao(db);
        preflight = new PreflightService(dao);
    }

    private Map<String, Map<String, Object>> byKey() throws Exception {
        return preflight.checks().stream()
                .collect(Collectors.toMap(m -> (String) m.get("key"), m -> m));
    }

    private void setupOkScenario() throws Exception {
        String wav = dir.resolve("beep.wav").toString();
        assertTrue(MediaGenerator.makeToneWav(wav, 0.2, 880));
        long cid = dao.createCollection("语文", 120);
        int mid = (int) dao.addMedia("提示音", wav, 1);
        dao.createNode(cid, -5, "考前5分钟", mid, 80, 0, 1);
        String when = LocalDateTime.now().plusMinutes(5)
                .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
        dao.createSchedule(cid, "正式考试", when.substring(0, 10), when.substring(11));
    }

    /** 素材缺失/未审核/无日程，自动检查就不过——勾了也不 ready。 */
    @Test
    void autoCheckBlocksReady() throws Exception {
        // 场景一：有日程但节点没配素材——素材自检必须拦住
        long cid = dao.createCollection("语文", 120);
        dao.createNode(cid, -5, "考前5分钟", null, 80, 0, 1);
        String when = LocalDateTime.now().plusMinutes(5)
                .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
        dao.createSchedule(cid, "正式考试", when.substring(0, 10), when.substring(11));

        Map<String, Map<String, Object>> checks = byKey();
        assertFalse((Boolean) checks.get("media").get("auto_ok"), "节点没配素材必须拦住");
        assertTrue((Boolean) checks.get("schedule").get("auto_ok"));

        for (String k : PreflightService.ITEMS) preflight.acknowledge(k, true);
        assertFalse(preflight.isReady(), "自动检查没过，全勾也不能 ready");

        // 场景二：新库配置齐全，同样的勾选应立刻生效
        Path dir2 = Files.createTempDirectory("ringing-preflight-ok-");
        Db db2 = new Db(dir2.resolve("test.db").toString());
        db2.initSchema();
        ScheduleDao dao2 = new ScheduleDao(db2);
        PreflightService pf2 = new PreflightService(dao2);
        String wav = dir2.resolve("beep.wav").toString();
        assertTrue(MediaGenerator.makeToneWav(wav, 0.2, 880));
        long cid2 = dao2.createCollection("数学", 120);
        int mid2 = (int) dao2.addMedia("提示音", wav, 1);
        dao2.createNode(cid2, -5, "考前5分钟", mid2, 80, 0, 1);
        dao2.createSchedule(cid2, "正式考试", when.substring(0, 10), when.substring(11));
        for (String k : PreflightService.ITEMS) pf2.acknowledge(k, true);
        assertTrue(pf2.isReady(), "修好后同样的勾选应立刻生效");
    }

    /** 四项齐全但只勾三项仍锁住；全勾才 ready；reset 重新锁住。 */
    @Test
    void allFourAcksRequired() throws Exception {
        setupOkScenario();
        assertTrue(preflight.isReady() == false, "还没勾，不能 ready");

        for (String k : PreflightService.ITEMS) preflight.acknowledge(k, true);
        assertTrue(preflight.isReady());

        preflight.acknowledge("media", false);
        assertFalse(preflight.isReady(), "撤回任一项立刻锁住");

        preflight.acknowledge("media", true);
        assertTrue(preflight.isReady());

        preflight.reset();
        assertFalse(preflight.isReady(), "reset 后必须重新确认");
    }

    /** 演练模式（late_seconds 被改小）必须被拦住。 */
    @Test
    void drillModeIsDetected() throws Exception {
        setupOkScenario();
        dao.setSetting("late_seconds", "5");
        for (String k : PreflightService.ITEMS) preflight.acknowledge(k, true);

        Map<String, Map<String, Object>> checks = byKey();
        assertFalse((Boolean) checks.get("drill_mode").get("auto_ok"));
        assertFalse(preflight.isReady(), "演练配置下不允许进入待命");
    }
}
