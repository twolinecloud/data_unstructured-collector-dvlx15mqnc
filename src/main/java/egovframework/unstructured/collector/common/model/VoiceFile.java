package egovframework.unstructured.collector.common.model;

import java.nio.file.Path;

/** 수집 구간을 통과한 실제 파일. */
public record VoiceFile(
        VoiceTarget target,  // 이 파일이 어느 대상의 것인지
        Path path,           // 로컬(또는 PV) 경로
        long sizeBytes,      // 크기
        String format,       // 추정 포맷(m4a/mp4/wav/unknown)
        boolean decrypted    // 복호화를 거쳤는지
) {
    public VoiceFile withPath(Path newPath, long newSize, boolean nowDecrypted) {
        return new VoiceFile(target, newPath, newSize, format, nowDecrypted);
    }

    /** 포맷만 바꾼 사본 — 복호화 직후 다시 판별한 값을 얹는 데 쓴다. */
    public VoiceFile withFormat(String newFormat) {
        return new VoiceFile(target, path, sizeBytes, newFormat, decrypted);
    }
}
