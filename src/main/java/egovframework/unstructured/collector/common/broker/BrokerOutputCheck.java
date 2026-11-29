package egovframework.unstructured.collector.common.broker;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

/** 브로커가 만든 파일이 우리 파일시스템에 보이는데 수신 폴더 밖인지 판정한다. */
public final class BrokerOutputCheck {

    private BrokerOutputCheck() {}

    /**
     * @param brokerFilePath 브로커가 알려준 산출 경로(절대경로 기대)
     * @param meetDir        우리 접견 수신 디렉터리
     * @return 즉시 실패시켜야 하면 그 사유. 판단할 수 없거나 정상이면 {@code empty}
     */
    public static Optional<String> mismatch(String brokerFilePath, String meetDir) {
        if (brokerFilePath == null || brokerFilePath.isBlank() || meetDir == null || meetDir.isBlank()) {
            return Optional.empty();
        }
        Path produced;
        try {
            produced = Path.of(brokerFilePath);
        } catch (Exception e) {
            return Optional.empty();   // 다른 OS 표기 등 — 판단 불가면 기존대로 기다린다
        }
        if (!produced.isAbsolute() || !Files.isRegularFile(produced)) {
            return Optional.empty();
        }
        Path receive = Path.of(meetDir).toAbsolutePath().normalize();
        Path parent = produced.toAbsolutePath().normalize().getParent();
        if (parent != null && parent.equals(receive)) {
            return Optional.empty();
        }
        return Optional.of("브로커가 파일을 우리 수신 폴더 밖에 만들었다 — 산출 " + produced
                + " / 수신 " + receive + ". 브로커를 local 프로파일로 띄우거나 BROKER_OUTPUT_DIR 을 수신 폴더로 맞출 것"
                + " (시뮬레이터 [브로커 연결 확인] 으로 대조)");
    }
}
