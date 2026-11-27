package com.ringing.exam.db;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.Optional;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

class ClaimNextTest {
    private Db db;
    private ScheduleDao dao;

    @BeforeEach
    void setUp() throws Exception {
        Path dir = Files.createTempDirectory("ringing-claim-");
        db = new Db(dir.resolve("test.db").toString());
        db.initSchema();
        dao = new ScheduleDao(db);
    }

    @Test
    void twoWorkersMustClaimDifferentRows() throws Exception {
        long cid = dao.createCollection("语文", 120);
        int mid = (int) dao.addMedia("提示音", "data/media/beep.wav", 1);
        dao.createNode(cid, -10, "考前10分钟", mid, 80, 0, 1);
        dao.createNode(cid, -5, "考前5分钟", mid, 80, 0, 2);
        long sid = dao.createSchedule(cid, "演示日程", "2026-11-25", "15:00:00");
        assertEquals(2, dao.listPending(sid).size(), "应生成两条待触发行");

        LocalDateTime probe = LocalDateTime.of(2026, 11, 25, 15, 0, 0);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        Future<Optional<ScheduleState>> f1 = pool.submit(() -> {
            start.await(); return dao.claimNext(probe, "worker-A");
        });
        Future<Optional<ScheduleState>> f2 = pool.submit(() -> {
            start.await(); return dao.claimNext(probe, "worker-B");
        });
        start.countDown();

        ScheduleState a = f1.get(5, TimeUnit.SECONDS).orElseThrow();
        ScheduleState b = f2.get(5, TimeUnit.SECONDS).orElseThrow();
        pool.shutdownNow();

        assertNotEquals(a.id(), b.id(), "两个实例不能拿到同一行");
        System.out.println("worker-A -> state #" + a.id() + " / " + a.nodeTitle());
        System.out.println("worker-B -> state #" + b.id() + " / " + b.nodeTitle());

        assertTrue(dao.reportResult(a.id(), "success", "A 播完"));
        assertTrue(dao.reportResult(b.id(), "success", "B 播完"));
        assertTrue(dao.nextPending(probe).isEmpty(), "全部回执后队列应清空");
    }
}
