package egovframework.unstructured.collector.image.store;

import egovframework.unstructured.collector.image.model.ImageFormat;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.regex.Pattern;

/** 수용자 사진 파일 찾기 — 챗봇 연동 API({@code GET /api/v1/image/photos/{corrNo}/file})가 쓴다. */
@Log4j2
@Component
@RequiredArgsConstructor
public class PhotoFileLocator {

    /** 교정번호 — 영숫자 1~20자. 실데이터는 숫자 18자리, 시험 데이터는 {@code SIMIMG} · {@code DMYIMG} 접두. */
    static final Pattern CORR_NO = Pattern.compile("[A-Za-z0-9]{1,20}");

    /** 거절 사유 — 사용자 안내는 짧게, 경로 같은 내부 값은 {@link Rejection#detail()} 로만(서버 로그). */
    public enum Reason {
        INVALID_CORR_NO("교정번호 형식을 확인해 주세요."),
        NOT_MAPPED("해당 수용자의 사진이 없습니다."),
        FILE_MISSING("해당 수용자의 사진이 없습니다."),
        PATH_ESCAPE("허용되지 않은 사진 경로입니다."),
        STORAGE_ERROR("사진 저장소를 읽지 못했습니다. 잠시 후 다시 시도해 주세요."),
        UNSUPPORTED("사진 파일 형식을 확인할 수 없습니다.");

        private final String message;

        Reason(String message) {
            this.message = message;
        }

        public String message() {
            return message;
        }
    }

    /** 사진 파일을 내줄 수 없다 — {@link #getMessage()} 는 응답 안내, {@link #detail()} 는 서버 로그. */
    public static class Rejection extends RuntimeException {
        private final Reason reason;
        private final String detail;

        Rejection(Reason reason, String detail) {
            this(reason, detail, null);
        }

        Rejection(Reason reason, String detail, Throwable cause) {
            super(reason.message(), cause);
            this.reason = reason;
            this.detail = detail;
        }

        public Reason reason() {
            return reason;
        }

        public String detail() {
            return detail;
        }
    }

    /**
     * 내줄 사진 파일.
     *
     * @param path         실제 경로(링크 · 정션까지 푼 것 — 저장소 루트의 그 수용자 폴더 바로 아래로 확인됨)
     * @param contentType  {@code image/jpeg} · {@code image/png} 등
     * @param lastModified 수정 시각(ms) — {@code Last-Modified}
     * @param etag         순번 · 수정 시각 · 크기로 만든 강한 ETag(따옴표 포함) — 파일을 읽지 않고 만든다
     */
    public record PhotoFile(
            Path path,           // 실제 경로(링크 · 정션까지 푼 것 — 저장소 루트의 그 수용자 폴더 바로 아래로 확인됨)
            String contentType,  // {@code image/jpeg} · {@code image/png} 등
            long size,
            long lastModified,   // 수정 시각(ms) — {@code Last-Modified}
            String etag          // 순번 · 수정 시각 · 크기로 만든 강한 ETag(따옴표 포함) — 파일을 읽지 않고 만든다
    ) {}

    private final InmatePhotoRepository photos;
    private final ImageFileStore store;

    /** 교정번호의 사진 파일을 찾는다. */
    public PhotoFile locate(String corrNo) {
        if (corrNo == null || !CORR_NO.matcher(corrNo).matches()) {
            throw new Rejection(Reason.INVALID_CORR_NO, "교정번호 형식 위반 — " + printable(corrNo));
        }
        InmatePhotoRepository.Mapped m = photos.findMapped(corrNo)
                .filter(x -> StringUtils.hasText(x.photoPath()))
                .orElseThrow(() -> new Rejection(Reason.NOT_MAPPED, "매핑 없음 — " + corrNo));
        String mappedPath = m.photoPath().trim();
        if (mappedPath.indexOf('\0') >= 0) {
            throw new Rejection(Reason.PATH_ESCAPE, "매핑 경로에 NUL 문자 — " + corrNo + " → " + printable(mappedPath));
        }

        Path base;
        Path baseReal;
        try {
            base = store.outputRoot().toFile().getCanonicalFile().toPath();
            baseReal = base.toRealPath();
        } catch (IOException e) {   // 없음(NoSuchFile) 포함 — 저장소 루트가 없거나 PV 가 응답하지 않는다
            throw new Rejection(Reason.STORAGE_ERROR, "저장소 루트를 읽지 못했다 — " + corrNo + " (" + e + ")", e);
        }
        String dirName = ImageFileStore.safe(corrNo);   // 형식 검사를 통과해 safe() 가 바꿀 글자가 없다

        Path real;
        BasicFileAttributes attrs;
        try {
            // 1차 — 표기상 위치(.. · 중복 구분자 정리). 저장소 밖이거나 그 수용자 폴더 바로 아래가 아니면 거절
            Path file = new File(mappedPath).getCanonicalFile().toPath();
            if (!file.startsWith(base)) {
                throw new Rejection(Reason.PATH_ESCAPE, "저장소 밖 경로 — " + corrNo + " → " + file + " (저장소 " + base + ")");
            }
            if (!base.resolve(dirName).equals(file.getParent())) {
                throw new Rejection(Reason.PATH_ESCAPE, "그 수용자 폴더 밖 경로 — " + corrNo + " → " + file);
            }
            // 2차 — 실제 위치(심볼릭 링크 · 정션까지 해소).
            real = file.toRealPath();
            if (!baseReal.resolve(dirName).equals(real.getParent())) {
                throw new Rejection(Reason.PATH_ESCAPE, "링크 · 정션으로 그 수용자 폴더 밖 — " + corrNo + " → " + file + " ⇒ " + real);
            }
            attrs = Files.readAttributes(real, BasicFileAttributes.class);
        } catch (InvalidPathException e) {
            throw new Rejection(Reason.PATH_ESCAPE, "매핑 경로 형식 오류 — " + corrNo + " → " + printable(mappedPath));
        } catch (NoSuchFileException e) {
            throw new Rejection(Reason.FILE_MISSING, "매핑은 있으나 파일이 없다 — " + corrNo + " → " + mappedPath);
        } catch (IOException e) {
            throw new Rejection(Reason.STORAGE_ERROR, "저장소 I/O 오류 — " + corrNo + " → " + mappedPath + " (" + e + ")", e);
        }
        if (!attrs.isRegularFile()) {
            throw new Rejection(Reason.FILE_MISSING, "일반 파일이 아니다 — " + corrNo + " → " + real);
        }
        String contentType = contentTypeOf(real);
        if (contentType == null) {
            throw new Rejection(Reason.UNSUPPORTED, "사진 형식을 알 수 없다 — " + corrNo + " → " + real);
        }
        long modified = attrs.lastModifiedTime().toMillis();
        long size = attrs.size();
        String etag = "\"" + m.imageSn() + "-" + Long.toHexString(modified) + "-" + Long.toHexString(size) + "\"";
        return new PhotoFile(real, contentType, size, modified, etag);
    }

    /** 응답 형식 — 확장자(저장 규칙이 매직 넘버로 정한 것)를 먼저, 모르면 {@link Files#probeContentType}. */
    static String contentTypeOf(Path file) {
        String name = file.getFileName().toString();
        int dot = name.lastIndexOf('.');
        ImageFormat byExt = dot < 0 ? null : ImageFormat.fromExt(name.substring(dot + 1));
        if (byExt != null) {
            return byExt.mediaType();
        }
        try {
            ImageFormat probed = ImageFormat.fromMediaType(Files.probeContentType(file));
            return probed == null ? null : probed.mediaType();
        } catch (IOException e) {
            log.debug("[Image] 사진 형식 추정 실패 — {} ({})", file, e.getMessage());
            return null;
        }
    }

    /** 로그용 — 거절한 요청 값을 그대로 찍지 않는다(제어 문자 치환 · 길이 제한, 로그 주입 방지). */
    static String printable(String s) {
        if (s == null) {
            return "null";
        }
        String t = s.length() > 40 ? s.substring(0, 40) + "…" : s;
        return t.replaceAll("\\p{Cntrl}", "?");
    }
}
