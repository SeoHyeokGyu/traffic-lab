package lab.traffic.loadrunner.api;

/**
 * 시나리오 부하 코드가 사용하는 계측 HTTP 호출기(결정 018).
 *
 * <p>예정 시각부터 잰 지연 시간과 {@link ResponseClassifier}가 판정한 {@link Outcome}을
 * 부하 생성기 1초 집계기에 기록한다.
 */
public interface MeasuredHttpClient {

    LoadResponse execute(LoadRequest request, ResponseClassifier classifier);
}
