package lab.traffic.loadrunner.api;

import java.util.Map;
import java.util.Objects;

/**
 * 부하 생성기 호출기에 전달하는 HTTP 요청 명세.
 */
public record LoadRequest(
        HttpMethod method,
        String path,
        Map<String, String> headers,
        String body,
        RequestKind kind,
        String tag) {

    public LoadRequest {
        Objects.requireNonNull(method, "method must not be null");
        Objects.requireNonNull(path, "path must not be null");
        Objects.requireNonNull(kind, "kind must not be null");
        headers = headers == null ? Map.of() : Map.copyOf(headers);
    }

    /**
     * 주 요청 GET 생성.
     */
    public static LoadRequest get(String path) {
        return new LoadRequest(HttpMethod.GET, path, Map.of(), null, RequestKind.PRIMARY, null);
    }

    /**
     * 주 요청 POST 생성.
     */
    public static LoadRequest post(String path, String body) {
        return new LoadRequest(HttpMethod.POST, path, Map.of(), body, RequestKind.PRIMARY, null);
    }

    /**
     * 시나리오 지표로만 집계하는 보조 요청 생성.
     */
    public static LoadRequest auxiliary(HttpMethod method, String path, String tag) {
        return new LoadRequest(method, path, Map.of(), null, RequestKind.AUXILIARY, tag);
    }
}
