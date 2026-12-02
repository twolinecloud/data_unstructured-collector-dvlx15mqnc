package egovframework.unstructured.collector.common.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.log4j.Log4j2;
import org.springframework.context.annotation.Profile;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.UrlPathHelper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

/** 개발 · 로컬이 아닌 프로필에서 시뮬레이터 · 장애 주입 · 시험 실행 API 와 시뮬레이터 화면 · 샘플을 막는다(운영은 정기 배치 · admin 연동 · 사진 수동 실행만). */
@Log4j2
@Component
@Profile("!dev & !local")
@Order(Ordered.HIGHEST_PRECEDENCE)
public class MockApiBlockFilter extends OncePerRequestFilter {

    /** 앞부분이 이 경로와 같거나 이 경로 아래면 막는다. */
    static final List<String> BLOCKED_PATHS = List.of("/api/v1/mock", "/api/v1/voice/faults",
            // 음성 직접 실행(시험 · 수동) — 운영 실행은 정기 배치 · admin 연동(/internal) 만
            "/api/v1/voice/batches/daily", "/api/v1/voice/batches/periodic", "/api/v1/voice/batches/manual",
            "/api/v1/voice/batches/resume", "/api/v1/voice/batches/on-demand", "/api/v1/voice/idempotency",
            // 시뮬레이터 화면(옛 주소 포함) · 시험 샘플
            "/unstructured_collector_simulator.html", "/voice_collector_simulator.html", "/samples");

    private static final String BODY = "{\"message\":\"운영 환경에서는 제공하지 않는 API 입니다\"}";

    private final UrlPathHelper pathHelper = new UrlPathHelper();

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        // 두 값을 다 본다 — 앞은 인코딩 · 세미콜론 · 겹슬래시를 푼 값이고, 뒤는 서블릿 컨테이너가 '..' 까지 정규화한 값이다.
        String path = pathHelper.getPathWithinApplication(request);
        if (!isBlocked(path) && !isBlocked(request.getServletPath())) {
            chain.doFilter(request, response);
            return;
        }
        log.warn("[Security] 시뮬레이터 API 차단 — {} {}", request.getMethod(), path.replaceAll("[\\r\\n]", "_"));
        response.setStatus(HttpServletResponse.SC_NOT_FOUND);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write(BODY);
    }

    static boolean isBlocked(String path) {
        if (path == null) {
            return false;
        }
        return BLOCKED_PATHS.stream().anyMatch(p -> path.equals(p) || path.startsWith(p + "/"));
    }
}
