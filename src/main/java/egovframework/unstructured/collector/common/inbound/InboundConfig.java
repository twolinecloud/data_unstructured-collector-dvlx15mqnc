package egovframework.unstructured.collector.common.inbound;

import egovframework.unstructured.collector.common.config.VoiceDirState;
import egovframework.unstructured.collector.common.config.VoiceProperties;
import egovframework.unstructured.collector.common.config.VoiceProperties.InboundNaming;
import lombok.extern.log4j.Log4j2;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

import java.time.Clock;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 파일 확보({@link SourceFileAcquirer}) 빈 — 보라미 동기화 폴더 방식 하나뿐이다(XVARM 브로커 · 되돌리기는 2026-12-04 지웠다). */
@Log4j2
@Configuration
public class InboundConfig {

    /** 날짜 폴더({@code YYYYMMDD}) · 끝 표식 판정은 KST 로 한다(차트 TZ 와 무관하게). */
    public static final ZoneId KST = ZoneId.of("Asia/Seoul");

    /** 지운 · 이름이 바뀐 환경 변수 — 남아 있으면 값은 무시되므로 기동 로그에 알린다(2026-12-04 XVARM 제거). */
    static final Map<String, String> RETIRED_ENV = retiredEnv();

    @Bean
    public SourceFileAcquirer sourceFileAcquirer(VoiceProperties props, VoiceDirState dirs, Environment env) {
        VoiceProperties.Inbound in = props.inbound();
        check(in.naming());
        SyncedFolderAcquirer synced = synced(props, dirs, Clock.system(KST));
        log.info("[Mode] 파일 확보 — {} · 접견 동기화 폴더 {} · 사진 동기화 폴더 {} · {} | 동기화 폴더 규칙: {}",
                synced.mode(), dirs.receiveMeet(), dirs.receivePhoto(), synced.sortLine(), rulesLine(in));
        List<String> left = retiredLeft(env);
        if (!left.isEmpty()) {
            log.warn("[Mode] 더 이상 쓰지 않는 환경 변수가 남아 있다 — 값은 무시된다(차트 · ConfigMap 에서 지울 것): {}", left);
        }
        return synced;
    }

    /** 동기화 폴더 규칙 한 줄 — 기동 로그 · 상태 API · 흐름 설명이 같은 문구를 쓴다. */
    public static String rulesLine(VoiceProperties.Inbound in) {
        return "이름 " + in.naming() + " · 날짜 폴더 " + (in.dateSubdir() ? "씀" : "안 씀") + "(최근 " + in.lookbackDays() + "일)"
                + " · 대조 " + in.reconcile().intervalSec() + "초 간격 · 예산 " + in.reconcile().budgetMin() + "분"
                + " · 재처리 " + in.reconcile().reopenRounds() + "회"
                + " · 끝 표식 " + (in.reconcile().doneMarker().isBlank() ? "안 봄" : in.reconcile().doneMarker())
                + " · 지우기 " + in.deleteAfter() + " · 보관 " + in.retentionDays() + "일"
                + " · 후처리 " + (InboundSorter.enabled(in) ? "정리 폴더로 옮김" : "안 함") + " · 제외 " + in.ignorePatterns();
    }

    /** 동기화 방식 — 폴더 읽기 · 대조기 · 확보를 같은 KST 시계로 묶는다. */
    static SyncedFolderAcquirer synced(VoiceProperties props, VoiceDirState dirs, Clock clock) {
        InboundLocator locator = ListingInboundLocator.of(dirs, props, clock);
        ArrivalReconciler reconciler = new PollingArrivalReconciler(locator, props, clock,
                PollingArrivalReconciler.threadSleeper());
        return new SyncedFolderAcquirer(reconciler, locator, props, dirs, clock);
    }

    /** 고를 수 없는 이름 규칙이면 사유와 함께 던진다 — 기동이 멈춘다. */
    static void check(InboundNaming naming) {
        if (naming == InboundNaming.MANIFEST) {
            throw new IllegalStateException("voice.inbound.naming=MANIFEST 는 아직 쓸 수 없다 — 보라미 목록 파일 형식이 정해지지 않았다(Q-a). "
                    + "DOC_ID · SAVE_NAME · ORIGINAL 중 하나로 둔다(VOICE_INBOUND_NAMING)");
        }
    }

    /** 남아 있는 지운 환경 변수 — '이름(사유)' 목록. 값은 적지 않는다. */
    static List<String> retiredLeft(Environment env) {
        List<String> out = new ArrayList<>();
        RETIRED_ENV.forEach((name, why) -> {
            if (env.containsProperty(name)) {
                out.add(name + "(" + why + ")");
            }
        });
        return out;
    }

    private static Map<String, String> retiredEnv() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("VOICE_ACQUIRE_MODE", "동기화 폴더만 쓴다");
        m.put("VOICE_XVARM_JOIN", "XVARM 조인 없음");
        m.put("VOICE_BROKER_MODE", "XVARM 브로커 없음");
        m.put("VOICE_BROKER_BASE_URL", "XVARM 브로커 없음");
        m.put("VOICE_BROKER_POLL_MS", "XVARM 브로커 없음");
        m.put("VOICE_BROKER_TIMEOUT_SEC", "XVARM 브로커 없음");
        m.put("VOICE_SCHEMA_XVARM", "XVARM 표를 읽지 않는다");
        m.put("VOICE_XVARM_MOCK_SCHEMA_XVARM", "XVARM 모의 표를 만들지 않는다");
        m.put("VOICE_XVARM_MODE", "이름이 바뀌었다 → VOICE_COMMON_FILE_MODE");
        m.put("VOICE_XVARM_MOCK_SCHEMA_SMSM", "이름이 바뀌었다 → VOICE_COMMON_FILE_MOCK_SCHEMA");
        m.put("VOICE_XVARM_ORIGINAL_DIR", "이름이 바뀌었다 → VOICE_SIM_ORIGINAL_DIR");
        return java.util.Collections.unmodifiableMap(m);
    }
}
