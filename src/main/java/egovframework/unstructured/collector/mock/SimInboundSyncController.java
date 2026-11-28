package egovframework.unstructured.collector.mock;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 보라미 동기화 흉내 — 시뮬레이터 화면의 [보라미 동기화 흉내] 버튼(XVARM 제거 2-7 · {@link SimInboundSync}).
 */
@Tag(name = "9. 시뮬레이터 (Mock 전용)",
        description = "시연 반복을 위한 초기화·미리보기. 운영에서는 /api/v1/mock/** 를 차단한다")
@RestController
@Profile({"dev", "local"})
@RequestMapping(value = "/api/v1/mock/inbound-sync", produces = MediaType.APPLICATION_JSON_VALUE)
@RequiredArgsConstructor
public class SimInboundSyncController {

    private final SimInboundSync sync;

    @Operation(summary = "보라미 동기화 흉내 — 동기화 폴더에 가상 행의 파일 넣기",
            description = """
                    동기화 방식(`voice.acquire.mode=SYNCED`)에서 보라미 배치가 할 일 — 접견 녹음 · 수용자 사진을 동기화 폴더에
                    `{DOC_ID}.{확장자}`(ORIGINAL 규칙이면 원본명)로 넣기 — 를 시뮬레이션 · 더미 데이터에 대해 흉내 냅니다.
                    데이터를 만들면 자동으로 한 번 돕니다(`voice.sim.inbound-sync-auto=true` 기본). 브로커 방식이면 아무것도 하지 않습니다.

                    ```json
                    { "kinds": ["MEET","PHOTO"], "target": "SIMULATOR", "days": 1, "limit": 500,
                      "faults": { "missing": 1, "zeroByte": 0, "tempName": 0, "ambiguous": 1, "fixAfterSec": 0 } }
                    ```

                    - 가상 행만 — `target` SIMULATOR(접견 키 `SIM-MEET-` · 사진 `SIMIMG`) · DASHBOARD(`DMY-MEET-` · `DMYIMG`) · 비우면 둘 다. 이미 처리된 접견은 넣지 않습니다
                    - 같은 이름이 있으면 그 자리에 덮어쓰고, 없으면 오늘 날짜 폴더(KST)에 넣습니다. 임시 이름에 쓰고 바꿔 끼웁니다
                    - 접견 구간 기본 = 어제 00:00 ~ 지금(`days` · `from` · `to` 로 바꿈)
                    - 장애 흉내(종류마다 앞에서부터 차례로): `missing` 안 넣음 → 예산 끝까지 기다린 뒤 '동기화 폴더에 파일이 없다' ·
                      `zeroByte` 크기 0 → '쓰기 안 끝남' · `tempName` 쓰는 중 이름(.part) → 없는 것으로 봄 ·
                      `ambiguous` 같은 이름 둘 → 기다리지 않고 '같은 이름 둘 이상'(DOC_ID 규칙만)
                    - `fixAfterSec` > 0 이면 그 초 뒤에 바로잡습니다(늦은 도착 · 쓰기 끝남) — 대조 간격 · 예산 안에서 다시 보는지 확인
                    - 응답에는 건수만 있습니다(DOC_ID · 파일 이름 없음)
                    """)
    @PostMapping
    public Map<String, Object> sync(@RequestBody(required = false) SimInboundSync.Request req) {
        return sync.sync(req, "MANUAL");
    }

    @Operation(summary = "보라미 동기화 흉내 — 상태",
            description = "모드 · 자동 여부 · 이름 규칙 · 마지막 흉내 결과(건수) · 바로잡기 대기 건수.")
    @GetMapping("/status")
    public Map<String, Object> status() {
        return sync.status();
    }

    @ExceptionHandler(IllegalArgumentException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public Map<String, Object> badRequest(IllegalArgumentException e) {
        return Map.of("message", e.getMessage());
    }
}
