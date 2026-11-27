import com.ringing.exam.core.MediaGenerator;
import javax.sound.sampled.*;
import java.io.File;

public class TestPlay {
    public static void main(String[] args) throws Exception {
        String wav = "data/media/beep.wav";
        boolean made = MediaGenerator.makeToneWav(wav, 1.0, 880);
        System.out.println("生成 WAV: " + made);
        System.out.println("时长: " + MediaGenerator.wavDuration(wav) + " 秒");

        System.out.println("\n可用音频设备:");
        Mixer.Info[] mixers = AudioSystem.getMixerInfo();
        if (mixers.length == 0) {
            System.out.println("  (无) — 环境没有音频输出设备");
        }
        for (Mixer.Info info : mixers) {
            System.out.println("  - " + info.getName());
        }

        System.out.println("\n尝试播放...");
        try (AudioInputStream in = AudioSystem.getAudioInputStream(new File(wav))) {
            Clip clip = AudioSystem.getClip();
            clip.open(in);
            clip.start();
            Thread.sleep(1200);
            clip.stop();
            clip.close();
            System.out.println("播放流程完成，无异常");
        } catch (Exception e) {
            System.out.println("播放失败: " + e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }
}
