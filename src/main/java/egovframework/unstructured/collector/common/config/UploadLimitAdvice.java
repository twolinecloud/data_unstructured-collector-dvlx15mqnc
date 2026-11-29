package egovframework.unstructured.collector.common.config;

import lombok.extern.log4j.Log4j2;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

import java.util.Map;

/** 업로드 한도 초과를 413 JSON 으로 — 컨트롤러 안의 {@code @ExceptionHandler} 로는 못 잡는다. */
@Log4j2
@RestControllerAdvice
public class UploadLimitAdvice {

    @Value("${spring.servlet.multipart.max-file-size:25MB}")
    private String maxFileSize;

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<Map<String, Object>> tooLarge(MaxUploadSizeExceededException e) {
        log.warn("[업로드] 한도 초과(413) — 한도 {}", maxFileSize);
        return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE).body(Map.of(
                "ok", false,
                "stage", "UPLOAD",
                "message", "업로드 한도(" + maxFileSize + ") 초과 — 서버에 닿기 전에 막혔다"));
    }
}
