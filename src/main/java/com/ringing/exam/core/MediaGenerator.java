package com.ringing.exam.core;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.sound.sampled.AudioFileFormat;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;

/** 素材工具：Java 标准库即可生成/读取 WAV，不需要任何语音包。 */
public final class MediaGenerator {
    public static final int RATE = 22050;

    private MediaGenerator() { }

    /** 生成一段短提示音（两端 50ms 淡入淡出防爆音）。演练用，避免无声却记 success。 */
    public static boolean makeToneWav(String path, double seconds, int freq) {
        try {
            Path p = Path.of(path).toAbsolutePath();
            Files.createDirectories(p.getParent());
            int n = (int) (RATE * seconds);
            byte[] pcm = new byte[n * 2];
            int fade = (int) (RATE * 0.05);
            for (int i = 0; i < n; i++) {
                double env = Math.min(1.0, Math.min(i / (double) fade, (n - i) / (double) fade));
                int val = (int) (12000 * env * Math.sin(2 * Math.PI * freq * i / RATE));
                pcm[i * 2] = (byte) (val & 0xFF);
                pcm[i * 2 + 1] = (byte) ((val >> 8) & 0xFF);
            }
            AudioFormat fmt = new AudioFormat(RATE, 16, 1, true, false);
            try (AudioInputStream in = new AudioInputStream(
                    new java.io.ByteArrayInputStream(pcm), fmt, n)) {
                AudioSystem.write(in, AudioFileFormat.Type.WAVE, p.toFile());
            }
            return wavDuration(path) > 0;
        } catch (Exception e) {
            return false;
        }
    }

    /** WAV 时长（秒）；坏文件返回 0。 */
    public static double wavDuration(String path) {
        try (AudioInputStream in = AudioSystem.getAudioInputStream(new File(path))) {
            AudioFormat fmt = in.getFormat();
            long frames = in.getFrameLength();
            return fmt.getFrameRate() > 0 ? frames / fmt.getFrameRate() : 0.0;
        } catch (Exception e) {
            return 0.0;
        }
    }
}
