package lab.traffic.loadrunner.api;

/**
 * HTTP 응답을 {@link Outcome} 네 가지 분류 중 하나로 판정한다(결정 017, 018).
 */
@FunctionalInterface
public interface ResponseClassifier {

    Outcome classify(LoadResponse response);

    /**
     * 상태 코드 기준 기본 분류기:
     * <ul>
     *   <li>전송 실패 또는 5xx → {@link Outcome#FAILURE}</li>
     *   <li>2xx → {@link Outcome#SUCCESS}</li>
     *   <li>429 → {@link Outcome#REJECTED}</li>
     *   <li>409 → {@link Outcome#CONTENTION}</li>
     *   <li>그 외 4xx → {@link Outcome#REJECTED}</li>
     * </ul>
     */
    static ResponseClassifier byHttpStatus() {
        return response -> {
            if (response.isTransportError()) {
                return Outcome.FAILURE;
            }
            int code = response.statusCode();
            if (code >= 500 || code < 200) {
                return Outcome.FAILURE;
            }
            if (code < 300) {
                return Outcome.SUCCESS;
            }
            if (code == 429) {
                return Outcome.REJECTED;
            }
            if (code == 409) {
                return Outcome.CONTENTION;
            }
            if (code >= 400) {
                return Outcome.REJECTED;
            }
            return Outcome.FAILURE;
        };
    }
}
