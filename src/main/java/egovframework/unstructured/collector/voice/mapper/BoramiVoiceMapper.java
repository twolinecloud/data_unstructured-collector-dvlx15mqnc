package egovframework.unstructured.collector.voice.mapper;

import egovframework.unstructured.collector.common.model.VoiceTarget;
import egovframework.unstructured.collector.voice.source.BoramiQueryParams;
import org.apache.ibatis.annotations.Param;
import org.egovframe.rte.psl.dataaccess.mapper.EgovMapper;

import java.util.List;

/** 보라미 음성 대상 조회 매퍼. */
@EgovMapper
public interface BoramiVoiceMapper {

    /** 접견 녹음 대상 — 특이수용자 → 녹취파일내역 → 공통파일기본 3단 조회(파일은 동기화 폴더에서 DOC_ID 로 찾는다). */
    List<VoiceTarget> selectMeetTargets(@Param("p") BoramiQueryParams p);

    /** 전화 녹음 대상 — 사용자통화내역 + 특이수용자 조인(정공법). */
    List<VoiceTarget> selectPhoneTargets(@Param("p") BoramiQueryParams p);

    /** 전화 대상을 {@code TELP_PTCR_PRSR_YN} 플래그만으로 고른다(지름길) — ⚠ 2026-09-12 실DB 에서 이 값이 전부 {@code '0'} 이었다. */
    List<VoiceTarget> selectPhoneTargetsByFlag(@Param("p") BoramiQueryParams p);

    /** 조회 전 연결·테이블 접근을 확인한다(진단용). 행이 없어도 예외가 없으면 접근 가능. */
    Integer probeImsc(@Param("p") BoramiQueryParams p);
}
