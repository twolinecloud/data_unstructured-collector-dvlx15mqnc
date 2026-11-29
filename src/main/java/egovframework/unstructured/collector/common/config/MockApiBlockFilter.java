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

/** 개발 · 로컬이 아닌 프로필에서 시뮬레이터 · 장애 주입 API 를 막는다. */
@Log4j2
@Component
@Profile("!dev & !local")
@Order(Ordered.HIGHEST_PRECEDENCE)
public class MockApiBlockFilter extends OncePerRequestFilter {

    /** 앞부분이 이 경로와 같거나 이 경로 아래면 막는다. */
    static final List<String> BLOCKED_PATHS = List.of("/api/v1/mock", "/api/v1/voice/faults");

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
