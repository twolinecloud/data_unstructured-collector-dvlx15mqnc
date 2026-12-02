package egovframework.unstructured.collector.common.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** 옛 배치({ROOT}/xvram/…) → 새 배치(decoding · wf9-spool · sim) — 기동 때 옮기고, 설정으로 준 경로 · 운영 시뮬레이션 폴더는 건드리지 않는다. */
class VoiceDirStateLegacyTest {

    @TempDir
    Path tmp;

    private VoiceDirState dirs(String profile, Map<String, String> extra) {
        Map<String, String> m = new HashMap<>(extra);
        m.put("voice.dirs.base-dir", tmp.toString().replace('\\', '/'));
        VoiceProperties props = new Binder(new MapConfigurationPropertySource(m)).bindOrCreate("voice", VoiceProperties.class);
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles(profile);
        DeployEnvPreset preset = new DeployEnvPreset(env, props, "");
        return new VoiceDirState(props, preset);
    }

    private static void write(Path p, String body) throws IOException {
        Files.createDirectories(p.getParent());
        Files.writeString(p, body, StandardCharsets.UTF_8);
    }

    @Test
    @DisplayName("옛 복호화 폴더(멱등 표식 · 사진 미도착 장부 · 평문 보존물) · WF9 스풀 · 시뮬레이션 원본을 새 자리로 옮기고 xvram 을 지운다")
    void movesLegacyLayout() throws IOException {
        Path legacy = tmp.resolve("xvram");
        write(legacy.resolve("decoding/.processed/meet-101"), "");
        write(legacy.resolve("decoding/inbound/photo-missing.tsv"), "DOC1\t2026-12-01");
        write(legacy.resolve("decoding/decrypted_A.wav"), "pcm");
        write(legacy.resolve("wf9-spool/job-1/job.json"), "{}");
        write(legacy.resolve("original_voice_files/SIM_meet_1.wav"), "dummy");

        VoiceDirState d = dirs("dev", Map.of());
        d.init();

        assertThat(d.work()).isEqualTo(tmp.resolve("decoding").toString().replace('\\', '/'));
        assertThat(tmp.resolve("decoding/.processed/meet-101")).exists();
        assertThat(tmp.resolve("decoding/inbound/photo-missing.tsv")).hasContent("DOC1\t2026-12-01");
        assertThat(tmp.resolve("decoding/decrypted_A.wav")).exists();
        assertThat(tmp.resolve("wf9-spool/job-1/job.json")).exists();
        assertThat(Path.of(d.work()).resolveSibling(VoiceDirState.REL_WF9_SPOOL)).isEqualTo(tmp.resolve("wf9-spool"));
        assertThat(tmp.resolve("sim/original_voice_files/SIM_meet_1.wav")).exists();
        assertThat(legacy).doesNotExist();
    }

    @Test
    @DisplayName("새 자리가 이미 있으면 파일 단위로 합친다 — 같은 이름은 새 자리 것을 두고 옛 것은 남긴다(xvram 도 남김)")
    void mergesWhenNewExists() throws IOException {
        Path legacy = tmp.resolve("xvram");
        write(tmp.resolve("decoding/.processed/meet-1"), "new");
        write(legacy.resolve("decoding/.processed/meet-1"), "old");
        write(legacy.resolve("decoding/.processed/meet-2"), "old2");

        dirs("dev", Map.of()).init();

        assertThat(tmp.resolve("decoding/.processed/meet-1")).hasContent("new");
        assertThat(tmp.resolve("decoding/.processed/meet-2")).hasContent("old2");
        assertThat(legacy.resolve("decoding/.processed/meet-1")).hasContent("old");
        assertThat(legacy.resolve("decoding/.processed/meet-2")).doesNotExist();
    }

    @Test
    @DisplayName("운영(prod) — 시뮬레이션 원본 폴더를 만들지 않고 옛 빈 폴더는 지운다 · 복호화 표식은 옮긴다")
    void prodSkipsSimulationFolder() throws IOException {
        Path legacy = tmp.resolve("xvram");
        Files.createDirectories(legacy.resolve("original_voice_files"));
        write(legacy.resolve("decoding/.processed/meet-7"), "");

        VoiceDirState d = dirs("prod", Map.of());
        d.init();

        assertThat(tmp.resolve("sim")).doesNotExist();
        assertThat(legacy).doesNotExist();
        assertThat(tmp.resolve("decoding/.processed/meet-7")).exists();
        assertThat(d.ensureDirs()).containsEntry("xvarmOriginal", "skipped");
        assertThat(tmp.resolve("decoding")).isDirectory();
        assertThat(tmp.resolve("esb/meet")).isDirectory();
    }

    @Test
    @DisplayName("설정으로 준 복호화 폴더 · 스풀 · 원본은 옮기지 않는다 — 옛 폴더도 그대로")
    void configuredPathsUntouched() throws IOException {
        Path legacy = tmp.resolve("xvram");
        write(legacy.resolve("decoding/.processed/meet-9"), "");
        write(legacy.resolve("wf9-spool/job-9/job.json"), "{}");
        write(legacy.resolve("original_voice_files/SIM_meet_9.wav"), "dummy");
        String custom = tmp.resolve("custom").toString().replace('\\', '/');

        VoiceDirState d = dirs("dev", Map.of("voice.dirs.work", custom + "/work", "voice.dirs.xvarm-original", custom + "/orig"));
        d.init();

        assertThat(d.work()).isEqualTo(custom + "/work");
        assertThat(legacy.resolve("decoding/.processed/meet-9")).exists();
        assertThat(legacy.resolve("wf9-spool/job-9/job.json")).exists();
        assertThat(legacy.resolve("original_voice_files/SIM_meet_9.wav")).exists();
        assertThat(tmp.resolve("decoding")).doesNotExist();
    }

    @Test
    @DisplayName("스풀만 설정으로 주면 복호화 폴더는 옮기고 옛 스풀은 그대로 둔다")
    void configuredSpoolUntouched() throws IOException {
        Path legacy = tmp.resolve("xvram");
        write(legacy.resolve("decoding/.processed/meet-3"), "");
        write(legacy.resolve("wf9-spool/job-3/job.json"), "{}");

        VoiceDirState d = dirs("dev", Map.of());
        ReflectionTestUtils.setField(d, "wf9SpoolDir", tmp.resolve("elsewhere").toString());
        d.init();

        assertThat(tmp.resolve("decoding/.processed/meet-3")).exists();
        assertThat(legacy.resolve("wf9-spool/job-3/job.json")).exists();
        assertThat(tmp.resolve("wf9-spool")).doesNotExist();
    }

    @Test
    @DisplayName("옛 폴더가 없거나 새 자리와 같으면 아무것도 하지 않는다")
    void noLegacyNoop() throws IOException {
        Path same = tmp.resolve("decoding");
        write(same.resolve(".processed/meet-1"), "");
        VoiceDirState.moveLegacy(same, same);
        VoiceDirState.moveLegacy(tmp.resolve("nothing"), tmp.resolve("x"));
        assertThat(same.resolve(".processed/meet-1")).exists();
        assertThat(tmp.resolve("x")).doesNotExist();
    }
}
