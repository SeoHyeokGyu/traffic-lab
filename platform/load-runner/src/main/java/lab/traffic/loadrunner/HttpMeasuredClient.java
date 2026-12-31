package lab.traffic.loadrunner;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import lab.traffic.loadrunner.api.LoadRequest;
import lab.traffic.loadrunner.api.LoadResponse;
import lab.traffic.loadrunner.api.MeasuredHttpClient;
import lab.traffic.loadrunner.api.Outcome;
import lab.traffic.loadrunner.api.RequestKind;
import lab.traffic.loadrunner.api.ResponseClassifier;

/** 부하 대상 Gateway 로 HTTP 요청을 보내고 응답 분류·지연을 SecondBucket 에 기록하는 계측 호출기. */
final class HttpMeasuredClient implements MeasuredHttpClient {

  /**
   * 열린 모델(FIXED_RATE)에서 coordinated omission 방지를 위해 가상 사용자의 예정 시작 시각을 전달한다. 실행 한 번에서 첫 번째로 보내는 요청만
   * 이 시각부터 지연을 잰다.
   */
  static final ScopedValue<ScheduledStart> SCHEDULED_START_NANOS = ScopedValue.newInstance();

  /** 가상 사용자 실행 한 번의 예정 시작 시각. 한 번만 쓰인다. */
  static final class ScheduledStart {

    private final long scheduledNanos;
    private final AtomicBoolean used = new AtomicBoolean();

    ScheduledStart(long scheduledNanos) {
      this.scheduledNanos = scheduledNanos;
    }

    /** 첫 호출에는 예정 시각(전송보다 늦으면 전송 시각)을, 그 뒤에는 전송 시각을 지연의 시작으로 돌려준다. */
    private long startNanos(long sendStartNanos) {
      return used.compareAndSet(false, true)
          ? Math.min(scheduledNanos, sendStartNanos)
          : sendStartNanos;
    }
  }

  private final HttpClient httpClient;
  private final String targetBaseUrl;
  private final SecondBucket bucket;

  /** 대상 Gateway URL 의 끝 슬래시를 정규화해 계측 클라이언트를 초기화한다. */
  HttpMeasuredClient(HttpClient httpClient, String targetBaseUrl, SecondBucket bucket) {
    this.httpClient = httpClient;
    this.targetBaseUrl =
        targetBaseUrl.endsWith("/")
            ? targetBaseUrl.substring(0, targetBaseUrl.length() - 1)
            : targetBaseUrl;
    this.bucket = bucket;
  }

  /**
   * HTTP 요청을 전송하고 응답 분류와 지연을 측정한다. {@link RequestKind#PRIMARY} 요청만 공통 1초 버킷({@link SecondBucket})에
   * 집계한다.
   */
  @Override
  public LoadResponse execute(LoadRequest request, ResponseClassifier classifier) {
    String path = request.path().startsWith("/") ? request.path() : "/" + request.path();
    URI uri = URI.create(targetBaseUrl + path);

    HttpRequest.Builder builder = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(10));
    request.headers().forEach(builder::header);

    HttpRequest.BodyPublisher bodyPublisher =
        request.body() == null
            ? HttpRequest.BodyPublishers.noBody()
            : HttpRequest.BodyPublishers.ofString(request.body());

    switch (request.method()) {
      case GET -> builder.GET();
      case POST -> builder.POST(bodyPublisher);
      case PUT -> builder.PUT(bodyPublisher);
      case DELETE -> builder.DELETE();
      case PATCH -> builder.method("PATCH", bodyPublisher);
    }

    // 열린 모델의 첫 요청은 예정 시각부터, 같은 가상 사용자의 이어지는 요청은 전송 시각부터 잰다. 앞선 요청의 시간이 더해지지 않게 한다.
    long sendStartNanos = System.nanoTime();
    long startNanos =
        SCHEDULED_START_NANOS.isBound()
            ? SCHEDULED_START_NANOS.get().startNanos(sendStartNanos)
            : sendStartNanos;
    LoadResponse loadResponse;
    try {
      HttpResponse<String> response =
          httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
      Map<String, String> headers = new HashMap<>();
      response.headers().map().forEach((k, v) -> headers.put(k, v.isEmpty() ? "" : v.getFirst()));
      loadResponse = LoadResponse.of(response.statusCode(), headers, response.body());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      loadResponse = LoadResponse.transportFailure(e);
    } catch (IOException e) {
      loadResponse = LoadResponse.transportFailure(e);
    }

    double latencyMillis = (System.nanoTime() - startNanos) / 1_000_000.0;
    if (request.kind() == RequestKind.PRIMARY) {
      Outcome outcome = classifier.classify(loadResponse);
      bucket.recordPrimary(outcome, latencyMillis);
    }
    return loadResponse;
  }
}
