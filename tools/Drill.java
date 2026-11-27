import com.ringing.exam.core.AudioEngine;
import com.ringing.exam.core.MediaGenerator;
import com.ringing.exam.core.Scheduler;
import com.ringing.exam.db.Db;
import com.ringing.exam.db.ScheduleDao;
import com.ringing.exam.db.ScheduleState;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

/** 端到端演练：4 个秒级节点，真线程 + 真音频引擎，验证整条调度链路。 */
public class Drill {
    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("ringing-drill-");
        Db db = new Db(dir.resolve("drill.db").toString());
        db.initSchema();
        ScheduleDao dao = new ScheduleDao(db);

        String wav = dir.resolve("beep.wav").toString();
        if (!MediaGenerator.makeToneWav(wav, 0.2, 880)) throw new IllegalStateException("WAV 生成失败");

        long cid = dao.createCollection("语文", 120);
        int mid = (int) dao.addMedia("提示音", wav, 1);
        LocalDateTime base = LocalDateTime.now().plusSeconds(2);
        int[] offsets = {-2, 0, 2, 4};
        String[] titles = {"立即节点", "第2秒节点", "第4秒节点", "第6秒节点"};
        for (int i = 0; i < offsets.length; i++) {
            dao.createNode(cid, offsets[i], titles[i], mid, 80, 0, i + 1);
        }
        String when = base.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
        long sid = dao.createSchedule(cid, "演练日程", when.substring(0, 10), when.substring(11));

        System.out.println("=== 开始演练，节点时刻 ===");
        for (ScheduleState st : dao.listPending(sid)) {
            System.out.println("  " + st.nodeTitle() + " -> " + st.plannedAt());
        }

        try (AudioEngine audio = new AudioEngine()) {
            Scheduler s = new Scheduler(dao, audio,
                    (kind, payload) -> System.out.println("[" + kind + "] " + payload),
                    dir.resolve(".instance.lock"));
            s.start();
            Thread.sleep(8000);
            s.stop();
        }

        System.out.println("=== 演练结果 ===");
        List<ScheduleState> rows = dao.listPending(sid);
        for (ScheduleState st : rows) {
            System.out.println("  " + st.nodeTitle() + " -> " + st.result() +
                    (st.message() == null ? "" : " / " + st.message()));
        }
        long ok = rows.stream().filter(x -> "success".equals(x.result())).count();
        System.out.println("成功 " + ok + "/" + rows.size());
        if (rows.isEmpty() || ok != rows.size()) System.exit(1);
    }
}
