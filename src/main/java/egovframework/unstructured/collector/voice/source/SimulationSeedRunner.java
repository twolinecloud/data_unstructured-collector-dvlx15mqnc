package egovframework.unstructured.collector.voice.source;

import egovframework.unstructured.collector.common.config.BoramiDbRouter;
import egovframework.unstructured.collector.common.config.VoiceProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/** 기동 시 시뮬레이션 데이터를 자동 생성한다({@code voice.sim.seed-on-startup=true}, 로컬 기본). */
@Log4j2
@Component
@RequiredArgsConstructor
public class SimulationSeedRunner implements ApplicationRunner {

    private final VoiceProperties props;
    private final SimulationDataService sim;
    private final BoramiDbRouter router;

    @Override
    public void run(ApplicationArguments args) {
        if (!props.sim().seedOnStartup()) {
            log.info("[Sim] 기동 시 자동 생성 꺼짐 — 시뮬레이터 [시뮬레이션 데이터 생성] 으로 만든다");
            return;
        }
        try {
            router.withTarget(BoramiDbRouter.DbTarget.LOCAL_H2, sim::seed);
        } catch (Exception e) {
            log.warn("[Sim] 기동 시 자동 생성 실패 — 시뮬레이터에서 다시 시도할 것 ({})", e.getMessage());
        }
    }
}
