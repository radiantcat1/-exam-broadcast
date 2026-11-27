package com.ringing.exam.core;

import org.junit.jupiter.api.Test;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import static org.junit.jupiter.api.Assertions.*;

class ClockTest {
    @Test
    void offsetTextRoundTrip() {
        assertEquals("T-45:00", Clock.offsetToText(-2700));
        assertEquals("0", Clock.offsetToText(0));
        assertEquals("T+120:00", Clock.offsetToText(7200));
        assertEquals(Integer.valueOf(-2700), Clock.textToOffset("T-45:00"));
        assertEquals(Integer.valueOf(0), Clock.textToOffset("0"));
        assertEquals(Integer.valueOf(30), Clock.textToOffset("T+00:30"));
        assertNull(Clock.textToOffset("乱写"));
    }

    @Test
    void plannedAtCrossesMidnightAndKeepsSeconds() {
        assertEquals(LocalDateTime.of(2026, 11, 25, 0, 0, 0),
                Clock.plannedAt("2026-11-25", "15:00", -54000));
        assertEquals(LocalDateTime.of(2026, 11, 24, 23, 55, 0),
                Clock.plannedAt("2026-11-25", "15:00", -54300));
        assertEquals(LocalDateTime.of(2026, 11, 25, 15, 0, 30),
                Clock.plannedAt("2026-11-25", "15:00:30", 0));
    }

    @Test
    void detectsTimeJump() {
        LocalDateTime t = LocalDateTime.of(2026, 11, 25, 15, 0, 0);
        assertNull(Clock.checkTimeJump(t.plusSeconds(30), t, 60));
        assertEquals("forward", Clock.checkTimeJump(t.plusSeconds(120), t, 60));
        assertEquals("backward", Clock.checkTimeJump(t.minusSeconds(120), t, 60));
    }

    @Test
    void generatesValidToneWav() throws Exception {
        Path dir = Files.createTempDirectory("ringing-media-");
        String wav = dir.resolve("beep.wav").toString();
        assertTrue(MediaGenerator.makeToneWav(wav, 0.5, 880));
        double dur = MediaGenerator.wavDuration(wav);
        assertTrue(dur > 0.4 && dur < 0.6, "时长应约 0.5 秒，实际 " + dur);
        assertFalse(MediaGenerator.makeToneWav(dir.resolve("bad.wav").toString(), 0, 880));
    }
}
