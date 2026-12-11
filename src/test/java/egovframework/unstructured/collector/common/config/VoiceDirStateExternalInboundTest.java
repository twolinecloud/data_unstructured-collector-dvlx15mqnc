package egovframework.unstructured.collector.common.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.mock.env.MockEnvironment;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** ESB 수신 폴더가 ROOT_DIR 밖(12-11 노드 NFS {RE|IR|IM}_3D_CC)이면 만들지 않는다 — 상대(ESB)가 만든 폴더만 쓴다. */
class VoiceDirStateExternalInboundTest {

    @TempDir
    Path tmp;

    private VoiceDirState dirs(String profile, Map<String, String> extra) {
        Map<String, String> m = new HashMap<>(extra);
        m.put("voice.dirs.base-dir", slash(tmp.resolve("root")));
        VoiceProperties props = new Binder(new MapConfigurationPropertySource(m)).bindOrCreate("voice", VoiceProperties.class);
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles(profile);
        return new VoiceDirState(props, new DeployEnvPreset(env, props, ""));
    }

    private static String slash(Path p) {
        return p.toString().replace('\\', '/');
    }

    @Test
    @DisplayName("ROOT_DIR 밖 수신 폴더 — 없으면 만들지 않고 missing · 있으면 exists · 우리 폴더(복호화 · 정리)는 그대로 만든다")
    void externalReceiveNotCreated() throws IOException {
        Path nfs = tmp.resolve("shared/metabuild/dev");
        Files.createDirectories(nfs.resolve("IR_3D_CC"));   // 사진 폴더만 상대가 만들어 둠
        VoiceDirState d = dirs("prod", Map.of(
                "voice.dirs.receive-meet", slash(nfs.resolve("RE_3D_CC")),
                "voice.dirs.receive-photo", slash(nfs.resolve("IR_3D_CC")),
                "voice.dirs.receive-phone", slash(nfs.resolve("IM_3D_CC"))));
        d.init();

        Map<String, String> r = d.ensureDirs();
        assertThat(r).containsEntry("receiveMeet", "missing")
                .containsEntry("receivePhone", "missing")
                .containsEntry("receivePhoto", "exists")
                .containsEntry("work", "exists");
        assertThat(nfs.resolve("RE_3D_CC")).doesNotExist();
        assertThat(nfs.resolve("IM_3D_CC")).doesNotExist();
        assertThat(tmp.resolve("root/decoding")).isDirectory();
        assertThat(tmp.resolve("root/meet")).isDirectory();
        assertThat(tmp.resolve("root/photo")).isDirectory();
    }

    @Test
    @DisplayName("수신 폴더를 비우면(개발계 · 로컬) ROOT_DIR 아래 esb/meet · photo · phone 을 전처럼 만든다")
    void defaultReceiveUnderRootCreated() {
        VoiceDirState d = dirs("dev", Map.of());
        d.init();

        assertThat(tmp.resolve("root/esb/meet")).isDirectory();
        assertThat(tmp.resolve("root/esb/photo")).isDirectory();
        assertThat(tmp.resolve("root/esb/phone")).isDirectory();
        assertThat(d.ensureDirs()).containsEntry("receiveMeet", "exists").containsEntry("receivePhoto", "exists");
    }

    @Test
    @DisplayName("이름만 ROOT_DIR 로 시작하는 옆 폴더(root2)는 밖으로 본다")
    void siblingPrefixIsOutside() {
        VoiceDirState d = dirs("prod", Map.of("voice.dirs.receive-meet", slash(tmp.resolve("root2/RE_3D_CC"))));
        d.init();

        assertThat(d.ensureDirs()).containsEntry("receiveMeet", "missing");
        assertThat(tmp.resolve("root2")).doesNotExist();
    }
}
