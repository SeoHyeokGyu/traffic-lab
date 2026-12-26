package lab.traffic.loadrunner;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import lab.traffic.loadrunner.api.LoadRequest;
import lab.traffic.loadrunner.api.LoadResponse;
import lab.traffic.loadrunner.api.MeasuredHttpClient;
import lab.traffic.loadrunner.api.Outcome;
import lab.traffic.loadrunner.api.RequestKind;
import lab.traffic.loadrunner.api.ResponseClassifier;

/** 부하 대상 Gateway 로 HTTP 요청을 보내고 응답 분류·지연을 SecondBucket 에 기록하는 계측 호출기. */
final class HttpMeasuredClient implements MeasuredHttpClient {

  /** 열린 모델(FIXED_RATE)에서 coordinated omission 방지를 위해 예정 시작 시각을 전달한다. */
  static final ScopedValue<Long> SCHEDULED_START_NANOS = ScopedValue.newInstance();

  private final HttpClient httpClient;
  private final String targetBaseUrl;
  private final SecondBucket bucket;

  HttpMeasuredClient(HttpClient httpClient, String targetBaseUrl, SecondBucket bucket) {
    this.httpClient = httpClient;
    this.targetBaseUrl =
        targetBaseUrl.endsWith("/")
            ? targetBaseUrl.substring(0, targetBaseUrl.length() - 1)
            : targetBaseUrl;
    this.bucket = bucket;
  }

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

    long sendStartNanos = System.nanoTime();
    long startNanos =
        SCHEDULED_START_NANOS.isBound()
            ? Math.min(SCHEDULED_START_NANOS.get(), sendStartNanos)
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
