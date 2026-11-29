package egovframework.unstructured.collector.mock;

/** 더미 데이터의 용도 — 누가 읽어 가는 데이터인가 — ⚠ 수용자기본 · 신상 테이블에는 쓰지 않는다. */
public enum DummyTarget {

    SIMULATOR("SIM", "simadm", "mock_", "시뮬레이터 — 시험 실행(TEST_BATCH)"),    // 시뮬레이터 2·3번 탭 수동 실행({@code test=true}, 시험 워터마크 {@code TEST_BATCH})만 읽는다
    DASHBOARD("DMY", "dmyadm", "dmy_", "대시보드 — 실제 배치(VOICE_ANALYSIS)");  // 실제 스케줄러 · {@code /internal/batch/run} · {@code /internal/batch/reprocess} 가 읽어

    private final String prefix;
    private final String usr;
    private final String filePrefix;
    private final String label;

    DummyTarget(String prefix, String usr, String filePrefix, String label) {
        this.prefix = prefix;
        this.usr = usr;
        this.filePrefix = filePrefix;
        this.label = label;
    }

    /** 키 · 교정번호 접두 — {@code SIM} / {@code DMY}. */
    public String prefix() {
        return prefix;
    }

    /** 생성자 {@code CRT_USR_ID} — 정리할 때 접두와 함께 조건으로 건다. */
    public String usr() {
        return usr;
    }

    /**
     * 더미 원본 파일명 접두. SIMULATOR 는 기존 시뮬레이션과 같은 {@code mock_} 이라 기존 정리가 같이 지운다.
     */
    public String filePrefix() {
        return filePrefix;
    }

    public String label() {
        return label;
    }

    /** 이미지 교정번호 접두 — {@code SIMIMG} / {@code DMYIMG}. SIMIMG 는 실제 이미지 수집이 대상에서 뺀다. */
    public String imagePrefix() {
        return prefix + "IMG";
    }

    /** 음성 대상 키(접견 TARE_FILE_NO · 전화 VRFC_ESTL_ID)가 이 용도의 것인가. */
    public boolean ownsKey(String key) {
        return key != null && (key.startsWith(prefix + "-MEET-") || key.startsWith(prefix + "-PHONE-"));
    }

    /** 키 표식 장애의 키(음성 대상 키 · 이미지 교정번호)가 이 용도의 것인가 — 초기화가 그 용도의 소진 표시만 지운다. */
    public boolean ownsScenarioKey(String key) {
        return ownsKey(key) || (key != null && key.startsWith(imagePrefix()));
    }

    /** 수집기 로컬 산출물의 이름이 대시보드 더미의 것인가. */
    public static boolean isDashboardLocalName(String name) {
        if (name == null) {
            return false;
        }
        String lower = name.toLowerCase();
        return name.startsWith("meet-DMY-") || name.startsWith("phone-DMY-")
                || lower.startsWith("dmy_") || lower.startsWith("decrypted_dmy_")
                || name.startsWith("DMYIMG") || name.startsWith("img_DMYIMG");
    }
}
