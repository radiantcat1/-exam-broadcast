package com.ringing.exam.core;

import org.junit.jupiter.api.Test;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;

class AudioEngineTest {
    private String tone() throws Exception {
        Path dir = Files.createTempDirectory("ringing-audio-");
        String wav = dir.resolve("beep.wav").toString();
        assertTrue(MediaGenerator.makeToneWav(wav, 0.3, 880));
        return wav;
    }

    /** P0：应急广播播完后，优先级归零，正式节点不再哑火。 */
    @Test
    void emergencyThenScheduleBothPlay() throws Exception {
        String wav = tone();
        try (AudioEngine a = new AudioEngine()) {
            assertTrue(a.play(wav, 80, 0.0, "emergency"), "应急广播应被接受");
            assertTrue(a.isPlaying());
            a.stop();                                   // 模拟应急广播结束
            assertFalse(a.isPlaying());
            assertTrue(a.play(wav, 80, 0.0, "schedule"), "★ 应急后正式节点必须还能播");
            a.stop();
        }
    }

    /** 低优先级不能打断正在播的高优先级。 */
    @Test
    void lowPriorityCannotInterruptHigh() throws Exception {
        String wav = tone();
        try (AudioEngine a = new AudioEngine()) {
            assertTrue(a.play(wav, 80, 0.0, "emergency"));
            assertFalse(a.play(wav, 80, 0.0, "preview"), "试听不能打断应急广播");
            a.stop();
        }
    }

    /** 缺素材返回 false 并发错误回调——不能记 success。 */
    @Test
    void missingFileFailsWithCallback() throws Exception {
        try (AudioEngine a = new AudioEngine()) {
            AtomicBoolean done = new AtomicBoolean(false);
            AtomicReference<String> err = new AtomicReference<>();
            a.setStateCallback((playing, e) -> { done.set(true); err.set(e); });
            assertFalse(a.play("D:/no/such/file.wav", 80, 0, "schedule"));
            assertTrue(done.get());
            assertNotNull(err.get());
        }
    }
}
