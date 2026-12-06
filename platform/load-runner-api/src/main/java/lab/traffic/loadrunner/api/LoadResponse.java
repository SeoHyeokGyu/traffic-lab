package lab.traffic.loadrunner.api;

import java.util.Map;

/**
 * 부하 생성기 호출기가 돌려주는 HTTP 응답 또는 전송 실패 결과.
 */
public record LoadResponse(
        int statusCode,
        Map<String, String> headers,
        String body,
        Throwable transportError) {

    public LoadResponse {
        headers = headers == null ? Map.of() : Map.copyOf(headers);
    }

    /**
     * 타임아웃·연결 실패 등 HTTP 응답을 받지 못한 전송 실패인지 여부.
     */
    public boolean isTransportError() {
        return transportError != null;
    }

    /**
     * 정상 수신된 HTTP 응답 생성.
     */
    public static LoadResponse of(int statusCode, Map<String, String> headers, String body) {
        return new LoadResponse(statusCode, headers, body, null);
    }

    /**
     * 전송 실패 응답 생성.
     */
    public static LoadResponse transportFailure(Throwable error) {
        return new LoadResponse(0, Map.of(), null, error);
    }
}
