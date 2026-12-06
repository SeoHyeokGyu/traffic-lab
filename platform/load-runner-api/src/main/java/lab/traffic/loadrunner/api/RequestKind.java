package lab.traffic.loadrunner.api;

/**
 * 요청이 공통 지표 대상인지 구분한다(시나리오 계약 설계 §4).
 */
public enum RequestKind {
    /** 공통 지표(TPS, 지연 백분위, 응답 분류율)에 포함하는 주 요청. */
    PRIMARY,
    /** 순번 확인, 가게 조회 등 시나리오 지표로만 집계하는 보조 요청. */
    AUXILIARY
}
