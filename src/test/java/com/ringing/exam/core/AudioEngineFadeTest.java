package com.ringing.exam.core;

import org.junit.jupiter.api.Test;

import javax.sound.sampled.AudioFileFormat;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** 淡入淡出：直接检查生成的 PCM 样本，不靠"听"。 */
class AudioEngineFadeTest {

    /** 无包络的方波：第一个样本就是满幅度，便于验证淡化效果。 */
    private String squareWav(double seconds) throws Exception {
        Path dir = Files.createTempDirectory("ringing-fade-");
        String wav = dir.resolve("square.wav").toString();
        int n = (int) (MediaGenerator.RATE * seconds);
        byte[] pcm = new byte[n * 2];
        for (int i = 0; i < n; i++) {
            int v = (i % 2 == 0) ? 12000 : -12000;
            pcm[i * 2] = (byte) v;
            pcm[i * 2 + 1] = (byte) (v >> 8);
        }
        AudioFormat fmt = new AudioFormat(MediaGenerator.RATE, 16, 1, true, false);
        try (AudioInputStream in = new AudioInputStream(
                new ByteArrayInputStream(pcm), fmt, n)) {
            AudioSystem.write(in, AudioFileFormat.Type.WAVE, Path.of(wav).toFile());
        }
        return wav;
    }

    private short[] samples(String wav) throws Exception {
        try (AudioInputStream in = AudioSystem.getAudioInputStream(new File(wav))) {
            byte[] b = in.readAllBytes();
            short[] out = new short[b.length / 2];
            for (int i = 0; i < out.length; i++) {
                out[i] = (short) (((b[i * 2 + 1] & 0xFF) << 8) | (b[i * 2] & 0xFF));
            }
            return out;
        }
    }

    private int maxAbs(short[] s, int from, int to) {
        int m = 0;
        for (int i = Math.max(0, from); i < Math.min(s.length, to); i++) {
            m = Math.max(m, Math.abs(s[i]));
        }
        return m;
    }

    /** 首尾被压低，中间保持原幅度。 */
    @Test
    void fadeEnvelopeApplied() throws Exception {
        String src = squareWav(0.4);
        AudioEngine a = new AudioEngine();
        String out = a.prepare(src, 80, 0.05);

        assertNotEquals(src, out, "fade>0 应生成处理后的缓存文件");
        short[] s = samples(out);
        int mid = maxAbs(s, s.length / 2 - 200, s.length / 2 + 200);
        int head = maxAbs(s, 0, 20);
        int tail = maxAbs(s, s.length - 20, s.length);

        assertTrue(mid >= 11000, "中间段应保留原幅度，实际=" + mid);
        assertTrue(head < mid * 0.3, "开头应被淡入压低，实际=" + head);
        assertTrue(tail < mid * 0.3, "结尾应被淡出压低，实际=" + tail);
    }

    /** fade 超过音频总时长时，中间仍要有一段原音量，不能整段变小。 */
    @Test
    void longFadeKeepsMiddleAudible() throws Exception {
        String src = squareWav(0.4);
        AudioEngine a = new AudioEngine();
        short[] s = samples(a.prepare(src, 80, 5.0));
        int mid = maxAbs(s, s.length / 2 - 100, s.length / 2 + 100);
        assertTrue(mid >= 11000, "超长 fade 时中间仍应是原音量，实际=" + mid);
    }

    /** fade=0 直接用原文件，不做任何重采样。 */
    @Test
    void zeroFadeUsesOriginal() throws Exception {
        String src = squareWav(0.2);
        AudioEngine a = new AudioEngine();
        assertEquals(src, a.prepare(src, 80, 0));
        assertEquals(src, a.prepare(src, 80, -1));
    }

    /** 同参数重复调用命中同一缓存文件。 */
    @Test
    void cacheReused() throws Exception {
        String src = squareWav(0.2);
        AudioEngine a = new AudioEngine();
        String first = a.prepare(src, 80, 0.03);
        String second = a.prepare(src, 80, 0.03);
        assertEquals(first, second);
        assertTrue(Files.exists(Path.of(first)));
    }

    /** 坏文件必须降级返回原路径，不能抛异常导致节点播不出来。 */
    @Test
    void badSourceDegrades() throws Exception {
        Path bad = Files.createTempDirectory("ringing-fade-bad-").resolve("fake.wav");
        Files.writeString(bad, "not a wav");
        AudioEngine a = new AudioEngine();
        assertEquals(bad.toString(), a.prepare(bad.toString(), 80, 0.05));
    }

    /** 带 fade 的真实播放请求仍要被接受。 */
    @Test
    void playWithFadeSucceeds() throws Exception {
        String src = squareWav(0.4);
        try (AudioEngine a = new AudioEngine()) {
            assertTrue(a.play(src, 80, 0.05, "schedule"));
            assertTrue(a.isPlaying());
            a.stop();
            assertFalse(a.isPlaying());
        }
    }
}
