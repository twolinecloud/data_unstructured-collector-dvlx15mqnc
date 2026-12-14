package egovframework.unstructured.collector.common.transfer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 테스트용 로컬 커넥터 — 실 HTTP 로 받아 {@link TestConnectorReceiver} 에 넘긴다.
 * 운영 코드에는 없다. 전송은 항상 REST 경로를 타므로 HTTP 직렬화 · gzip 헤더까지 검증된다.
 */
public final class TestConnectorServer implements AutoCloseable {

    private final HttpServer server;
    private final ObjectMapper om = new ObjectMapper();
    private volatile TestConnectorReceiver receiver;

    /** 테스트 비식별 — 주민번호 · 전화번호 숫자만 별표로(길이 유지). 운영 비식별은 실 커넥터가 한다. */
    private static final Pattern RRN = Pattern.compile("\\d{6}-?[1-4]\\d{6}");
    private static final Pattern PHONE = Pattern.compile("01[016789]-?\\d{3,4}-?\\d{4}");

    public TestConnectorServer(TestConnectorReceiver receiver) throws IOException {
        this.receiver = receiver;
        this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        this.server.createContext("/", this::handle);
        this.server.setExecutor(Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "test-connector");
            t.setDaemon(true);
            return t;
        }));
        this.server.start();
    }

    /** 수신 대역 주소 — 예: http://127.0.0.1:52341 */
    public String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    /** 이 서버가 받아 줄 수신기를 바꾼다(컨텍스트마다 새 수신기). */
    public void receiver(TestConnectorReceiver next) {
        this.receiver = next;
    }

    private void handle(HttpExchange ex) throws IOException {
        try (InputStream in = ex.getRequestBody()) {
            byte[] body = in.readAllBytes();
            String path = ex.getRequestURI().getPath();
            if (path.endsWith("/pipeline/deident/voice")) {
                deident(ex, body);
                return;
            }
            boolean gzipped = "gzip".equalsIgnoreCase(ex.getRequestHeaders().getFirst("Content-Encoding"));
            TestConnectorReceiver.Ack ack = receiver.receive(
                    name -> ex.getRequestHeaders().getFirst(name),
                    new ByteArrayInputStream(body), gzipped);
            write(ex, ack.status(), ack.body());
        } finally {
            ex.close();
        }
    }

    /** 음성 전사 비식별 — 요청의 text · segments 를 가리고 돌려준다(계약: text · segments · mode · piiItemCnt). */
    private void deident(HttpExchange ex, byte[] body) throws IOException {
        Map<String, Object> req = om.readValue(body, Map.class);
        boolean enabled = Boolean.TRUE.equals(req.get("deidentEnabled"));
        int[] count = {0};
        String text = mask(String.valueOf(req.getOrDefault("text", "")), enabled, count);
        List<Object> segs = null;
        if (req.get("segments") instanceof List<?> in) {
            segs = new ArrayList<>();
            for (Object o : in) {
                segs.add(o == null ? null : mask(String.valueOf(o), enabled, new int[1]));
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("text", text);
        out.put("segments", segs);
        out.put("mode", enabled ? "DEIDENT" : "BYPASS");
        out.put("piiItemCnt", count[0]);
        write(ex, 200, out);
    }

    private static String mask(String s, boolean enabled, int[] count) {
        if (!enabled || s == null) {
            return s;
        }
        String out = s;
        for (Pattern p : List.of(RRN, PHONE)) {
            Matcher m = p.matcher(out);
            StringBuffer sb = new StringBuffer();
            while (m.find()) {
                count[0]++;
                m.appendReplacement(sb, Matcher.quoteReplacement(m.group().replaceAll("\\d", "*")));
            }
            m.appendTail(sb);
            out = sb.toString();
        }
        return out;
    }

    private void write(HttpExchange ex, int status, Map<String, Object> body) throws IOException {
        byte[] out = om.writeValueAsBytes(body);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(status, out.length);
        ex.getResponseBody().write(out);
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
