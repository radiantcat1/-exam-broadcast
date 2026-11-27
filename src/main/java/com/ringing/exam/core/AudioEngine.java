package com.ringing.exam.core;

import javax.sound.sampled.*;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;

/**
 * 音频引擎：只负责把某个 WAV 按音量播出来，不管何时播。
 * ★ P0 修复：任何结束（自然结束 / stop / 出错）都走 endPlayFor() 归零优先级，
 *   否则应急广播(3)播完后，正式节点(2)会被 level < curPriority 永久丢弃。
 */
public class AudioEngine implements AutoCloseable {
    public static final Map<String, Integer> PRIORITY = Map.of(
            "preview", 1, "schedule", 2, "emergency", 3);

    /** 淡入淡出缓存放在系统临时目录，不依赖工作目录，也不污染项目 data/。 */
    private static final Path CACHE_DIR =
            Path.of(System.getProperty("java.io.tmpdir"), "ringing-audio-cache");
    private static final Object CACHE_LOCK = new Object();

    private final Object lock = new Object();
    private int curPriority = 0;
    private boolean playing = false;
    private long token = 0;
    private Clip clip;
    private BiConsumer<Boolean, String> callback = (p, e) -> { };

    /** 每次播放的专属回执，按 token 绑定：旧播放的迟到事件不会误伤新节点。 */
    private final Map<Long, BiConsumer<Boolean, String>> playCallbacks = new ConcurrentHashMap<>();

    /** cb(playing, error)。主线程里可据此 reportResult()。 */
    public void setStateCallback(BiConsumer<Boolean, String> cb) {
        this.callback = cb == null ? (p, e) -> { } : cb;
    }

    private void emit(boolean p, String err) {
        try { callback.accept(p, err); } catch (Exception ignored) { }
    }

    private void emitFor(long t, boolean p, String err) {
        BiConsumer<Boolean, String> cb = playCallbacks.get(t);
        if (cb != null) {
            try { cb.accept(p, err); } catch (Exception ignored) { }
        }
        emit(p, err);
    }

    public boolean play(String wavPath, int volume, double fadeSec, String priority) {
        return play(wavPath, volume, fadeSec, priority, null);
    }

    /**
     * 带专属回执的播放（调度引擎用）。
     * playCb 收到 (false, error) 表示本次播放结束；error 为 null 即正常播完。
     * 返回 true 只代表请求被接受，真实成败以回执为准。
     */
    public boolean play(String wavPath, int volume, double fadeSec, String priority,
                        BiConsumer<Boolean, String> playCb) {
        int level = PRIORITY.getOrDefault(priority, 2);
        synchronized (lock) {
            if (playing && level < curPriority) return false; // 试听不能打断正式节点
        }
        if (wavPath == null || wavPath.isBlank() || !new File(wavPath).exists()) {
            emit(false, "音频文件不存在：" + wavPath);
            return false;
        }
        String prepared = prepare(wavPath, volume, fadeSec);
        stopCurrentClip();                 // 新请求打断旧播放
        long myToken;
        synchronized (lock) {
            token++;
            myToken = token;
            curPriority = level;
            if (playCb != null) playCallbacks.put(myToken, playCb);
        }
        try {
            Clip c = AudioSystem.getClip();
            AudioInputStream in = AudioSystem.getAudioInputStream(new File(prepared));
            c.open(in);
            final long t = myToken;
            c.addLineListener(e -> {       // 自然播完时 LineListener 收到 STOP
                if (e.getType() == LineEvent.Type.STOP && c.getFramePosition() >= c.getFrameLength()) {
                    onNaturalEnd(t);
                }
            });
            // 音量：优先用 MASTER_GAIN；设备不支持时保持默认满音量，不能因此播不出声
            try {
                FloatControl gain = (FloatControl) c.getControl(FloatControl.Type.MASTER_GAIN);
                double g = Math.max(0.0, Math.min(1.0, volume / 100.0));
                float db = (float) (20 * Math.log10(Math.max(g, 0.0001)));
                gain.setValue(Math.max(gain.getMinimum(), Math.min(gain.getMaximum(), db)));
            } catch (Exception ignored) {
                // 某些输出设备不暴露 MASTER_GAIN：宁可音量不对，也要出声
            }
            synchronized (lock) { clip = c; playing = true; }
            c.start();
            emitFor(t, true, null);
            return true;
        } catch (Exception e) {
            endPlayFor(myToken, e.getMessage());
            return false;
        }
    }

    /** 立刻停掉当前播放（应急广播抢占时用）。 */
    public void stop() {
        long oldToken;
        synchronized (lock) { oldToken = token; token++; }
        stopCurrentClip();
        endPlayFor(oldToken, null);
    }

    public boolean isPlaying() {
        synchronized (lock) { return playing; }
    }

    public boolean preview(String wavPath, int volume) {
        return play(wavPath, volume, 0.0, "preview");
    }

    /** 播放中改音量：记录目标值，下次播放生效（Clip 也可实时改，这里简化）。 */
    public void setVolume(int v) { /* 预留：正式接界面时可实时改 MASTER_GAIN */ }

    /**
     * 生成带淡入淡出包络的临时 WAV；fadeSec<=0 或格式不支持时返回原文件。
     * 音量仍交给 MASTER_GAIN，这里只做 0→1→0 的包络，两者互不干扰。
     * 包级可见是为了单测能直接检查样本值。
     */
    String prepare(String src, int volume, double fadeSec) {
        if (src == null || src.isBlank() || fadeSec <= 0) return src;
        try {
            synchronized (CACHE_LOCK) {
                Files.createDirectories(CACHE_DIR);
                String key = md5(src + "|" + fadeSec).substring(0, 12);
                Path dst = CACHE_DIR.resolve("fade-" + key + ".wav");
                if (Files.exists(dst) && MediaGenerator.wavDuration(dst.toString()) > 0) {
                    return dst.toString();
                }
                return applyFade(src, dst.toString(), fadeSec) ? dst.toString() : src;
            }
        } catch (Exception e) {
            return src; // 淡化失败必须降级到原文件，不能让考试当天播不出声
        }
    }

    /** 给 16-bit PCM WAV 首尾乘淡入淡出包络；非 16-bit PCM 直接放弃。 */
    private static boolean applyFade(String src, String dst, double fadeSec) {
        try (AudioInputStream in = AudioSystem.getAudioInputStream(new File(src))) {
            AudioFormat fmt = in.getFormat();
            if (fmt.getSampleSizeInBits() != 16
                    || fmt.getEncoding() != AudioFormat.Encoding.PCM_SIGNED
                    || fmt.getFrameSize() <= 0) return false;
            byte[] pcm = in.readAllBytes();
            int channels = Math.max(1, fmt.getChannels());
            int frameSize = fmt.getFrameSize();
            int frames = pcm.length / frameSize;
            if (frames < 2) return false;
            int fadeN = Math.max(1, (int) Math.round(fadeSec * fmt.getFrameRate()));
            fadeN = Math.min(fadeN, frames / 2); // 短音频保护：中间至少留一段原音量
            if (fadeN < 1) return false;
            boolean bigEndian = fmt.isBigEndian();
            for (int i = 0; i < frames; i++) {
                double env = Math.min(1.0, Math.min(i / (double) fadeN,
                        (frames - 1 - i) / (double) fadeN));
                for (int ch = 0; ch < channels; ch++) {
                    int p = i * frameSize + ch * 2;
                    if (p + 1 >= pcm.length) break;
                    int s = bigEndian
                            ? ((pcm[p] & 0xFF) << 8) | (pcm[p + 1] & 0xFF)
                            : ((pcm[p + 1] & 0xFF) << 8) | (pcm[p] & 0xFF);
                    int v = Math.max(-32768, Math.min(32767, (int) Math.round(s * env)));
                    if (bigEndian) {
                        pcm[p] = (byte) (v >> 8);
                        pcm[p + 1] = (byte) v;
                    } else {
                        pcm[p] = (byte) v;
                        pcm[p + 1] = (byte) (v >> 8);
                    }
                }
            }
            AudioFormat outFmt = new AudioFormat(fmt.getFrameRate(), 16, channels, true, bigEndian);
            Path out = Path.of(dst).toAbsolutePath();
            Files.createDirectories(out.getParent());
            try (AudioInputStream outStream = new AudioInputStream(
                    new java.io.ByteArrayInputStream(pcm), outFmt, frames)) {
                AudioSystem.write(outStream, AudioFileFormat.Type.WAVE, out.toFile());
            }
            return MediaGenerator.wavDuration(dst) > 0;
        } catch (Exception e) {
            return false;
        }
    }

    private static String md5(String s) throws Exception {
        byte[] d = MessageDigest.getInstance("MD5").digest(s.getBytes(StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder();
        for (byte b : d) sb.append(String.format("%02x", b & 0xFF));
        return sb.toString();
    }

    private void stopCurrentClip() {
        Clip old;
        synchronized (lock) { old = clip; clip = null; }
        if (old != null) {
            try { if (old.isRunning()) old.stop(); } catch (Exception ignored) { }
            try { old.close(); } catch (Exception ignored) { }
        }
    }

    private void onNaturalEnd(long t) {
        synchronized (lock) {
            if (t != token) return; // 旧播放的迟到事件，不能清掉新播放状态
        }
        stopCurrentClip();
        endPlayFor(t, null);
    }

    /** ★ 唯一收尾出口：优先级必须在这里归零。 */
    private void endPlayFor(long t, String error) {
        synchronized (lock) {
            playing = false;
            curPriority = 0;
        }
        emitFor(t, false, error);
        playCallbacks.remove(t);
    }

    @Override
    public void close() { stop(); }
}
