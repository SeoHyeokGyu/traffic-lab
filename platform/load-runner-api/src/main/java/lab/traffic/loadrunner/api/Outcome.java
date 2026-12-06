package lab.traffic.loadrunner.api;

/**
 * 요청 응답의 네 가지 분류(기능 명세 §4.3).
 */
public enum Outcome {
    /** 요청한 일이 정상 처리됨 (예: 2xx). */
    SUCCESS,
    /** 시스템이 의도해서 거절함 (예: 429, 품절, 마감 후 신청). */
    REJECTED,
    /** 자원이 남아 있으나 경합 때문에 처리하지 못함 (예: 낙관적 락 재시도 소진, 락 대기 시간 초과). */
    CONTENTION,
    /** 서버 오류·타임아웃·연결 실패. */
    FAILURE
}
