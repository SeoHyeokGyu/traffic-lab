package lab.traffic.loadrunner;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import lab.traffic.loadrunner.api.LoadScenario;
import lab.traffic.loadrunner.api.MeasuredHttpClient;
import lab.traffic.loadrunner.api.ScenarioRunContext;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.experimental.Accessors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** 가상 스레드 기반 부하 생성 엔진(결정 017 · 018). */
@Component
public class LoadEngine {

  private static final JsonMapper MAPPER = JsonMapper.builder().build();

  private final ScenarioRegistry scenarioRegistry;
  private final String targetBaseUrl;
  private final String experimentServiceUrl;
  private final HttpClient targetHttpClient =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
  private final HttpClient controlHttpClient =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

  private final Map<UUID, ActiveRun> activeRuns = new ConcurrentHashMap<>();

  public LoadEngine(
      ScenarioRegistry scenarioRegistry,
      @Value("${load-runner.target-base-url:http://gateway:8080}") String targetBaseUrl,
      @Value("${load-runner.experiment-service-url:http://experiment-service:8080}")
          String experimentServiceUrl) {
    this.scenarioRegistry = scenarioRegistry;
    this.targetBaseUrl = targetBaseUrl;
    this.experimentServiceUrl =
        experimentServiceUrl.endsWith("/")
            ? experimentServiceUrl.substring(0, experimentServiceUrl.length() - 1)
            : experimentServiceUrl;
  }

  public void start(StartLoadRequest request) {
    LoadScenario scenario =
        scenarioRegistry
            .find(request.scenarioId())
            .orElseThrow(
                () -> new IllegalArgumentException("등록되지 않은 부하 시나리오입니다: " + request.scenarioId()));

    ActiveRun run = new ActiveRun(request.runId());
    if (activeRuns.putIfAbsent(request.runId(), run) != null) {
      return;
    }

    SecondBucket bucket = new SecondBucket();
    HttpMeasuredClient measuredClient =
        new HttpMeasuredClient(targetHttpClient, targetBaseUrl, bucket);

    ScenarioRunContext context =
        new ScenarioRunContext() {
          @Override
          public UUID runId() {
            return request.runId();
          }

          @Override
          public String scenarioId() {
            return request.scenarioId();
          }

          @Override
          public String axisId() {
            return request.axisId();
          }

          @Override
          public String strategyId() {
            return request.strategyId();
          }

          @Override
          public Map<String, Object> settings() {
            return request.settings() == null ? Map.of() : request.settings();
          }

          @Override
          public MeasuredHttpClient http() {
            return measuredClient;
          }

          @Override
          public void recordMetric(String metricId, double value) {
            bucket.recordScenarioMetric(metricId, value);
          }

          @Override
          public void recordEvent(String eventId, Map<String, String> attributes) {}

          @Override
          public boolean isStopRequested() {
            return run.stopRequested().get();
          }
        };

    Thread runnerThread =
        Thread.ofVirtual()
            .name("load-engine-" + request.runId())
            .start(() -> executeRun(request, scenario, context, bucket, run));
    run.runnerThread().set(runnerThread);
  }

  public void stop(UUID runId) {
    ActiveRun run = activeRuns.get(runId);
    if (run != null) {
      run.requestStop();
    }
  }

  public boolean isRunning(UUID runId) {
    ActiveRun run = activeRuns.get(runId);
    return run != null && !run.finished().get();
  }

  private void executeRun(
      StartLoadRequest request,
      LoadScenario scenario,
      ScenarioRunContext context,
      SecondBucket bucket,
      ActiveRun run) {
    long totalSeconds = Math.max(1L, request.rampSeconds() + request.holdSeconds());
    AtomicBoolean metricsLoopActive = new AtomicBoolean(true);
    AtomicInteger lastReportedSecond = new AtomicInteger(0);
    AtomicLong userSequence = new AtomicLong();

    Thread reporterThread =
        Thread.ofVirtual()
            .name("metrics-reporter-" + request.runId())
            .start(
                () -> {
                  for (int second = 1;
                      second <= totalSeconds
                          && metricsLoopActive.get()
                          && !run.stopRequested().get();
                      second++) {
                    try {
                      Thread.sleep(1000L);
                    } catch (InterruptedException e) {
                      Thread.currentThread().interrupt();
                      break;
                    }
                    String phase =
                        second <= request.rampSeconds() ? "RAMP" : resolveHoldPhase(request);
                    postSecondMetrics(request.runId(), second, phase, bucket.snapshotAndReset());
                    lastReportedSecond.set(second);
                  }
                });

    try {
      if ("FIXED_USERS".equalsIgnoreCase(request.mode())) {
        runFixedUsers(request, scenario, context, bucket, run, totalSeconds, userSequence);
      } else {
        runFixedRate(request, scenario, context, bucket, run, totalSeconds, userSequence);
      }
    } finally {
      run.stopRequested().set(true);
      metricsLoopActive.set(false);
      try {
        reporterThread.join(2000L);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
      if (reporterThread.isAlive()) {
        reporterThread.interrupt();
        try {
          reporterThread.join(500L);
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
        }
      }
      SecondBucket.BucketSnapshot tail = bucket.snapshotAndReset();
      if (tail.success() + tail.rejected() + tail.contention() + tail.failure() > 0) {
        postSecondMetrics(
            request.runId(), lastReportedSecond.get() + 1, resolveHoldPhase(request), tail);
      }
      run.finished().set(true);
      activeRuns.remove(request.runId());
      postComplete(request.runId(), run.stopRequested().get());
    }
  }

  private void runFixedRate(
      StartLoadRequest request,
      LoadScenario scenario,
      ScenarioRunContext context,
      SecondBucket bucket,
      ActiveRun run,
      long totalSeconds,
      AtomicLong userSequence) {
    int targetRps =
        Math.max(1, request.requestsPerSecond() == null ? 50 : request.requestsPerSecond());
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      for (int second = 0; second < totalSeconds && !run.stopRequested().get(); second++) {
        int currentRps = computeRpsForSecond(request, second, targetRps);
        bucket.setActiveUsers(currentRps);
        long intervalNanos = 1_000_000_000L / Math.max(1, currentRps);
        long secondStartNanos = System.nanoTime();

        for (int i = 0; i < currentRps && !run.stopRequested().get(); i++) {
          long seq = userSequence.incrementAndGet();
          long scheduledNanos = secondStartNanos + i * intervalNanos;
          executor.submit(
              () ->
                  ScopedValue.where(HttpMeasuredClient.SCHEDULED_START_NANOS, scheduledNanos)
                      .run(
                          () -> {
                            try {
                              scenario.executeVirtualUser(context, seq);
                            } catch (InterruptedException e) {
                              Thread.currentThread().interrupt();
                            } catch (Exception ignored) {
                            }
                          }));
          long targetNanos = secondStartNanos + (i + 1L) * intervalNanos;
          long sleepNanos = targetNanos - System.nanoTime();
          if (sleepNanos > 500_000L) {
            try {
              Thread.sleep(sleepNanos / 1_000_000L, (int) (sleepNanos % 1_000_000L));
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
              return;
            }
          }
        }

        long elapsedNanos = System.nanoTime() - secondStartNanos;
        long remainingNanos = 1_000_000_000L - elapsedNanos;
        if (remainingNanos > 1_000_000L && !run.stopRequested().get()) {
          try {
            Thread.sleep(remainingNanos / 1_000_000L);
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return;
          }
        }
      }
    }
  }

  private void runFixedUsers(
      StartLoadRequest request,
      LoadScenario scenario,
      ScenarioRunContext context,
      SecondBucket bucket,
      ActiveRun run,
      long totalSeconds,
      AtomicLong userSequence) {
    int users = Math.max(1, request.virtualUsers());
    long deadlineMillis = System.currentTimeMillis() + totalSeconds * 1000L;
    bucket.setActiveUsers(users);
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      for (int i = 0; i < users; i++) {
        executor.submit(
            () -> {
              while (!run.stopRequested().get() && System.currentTimeMillis() < deadlineMillis) {
                try {
                  scenario.executeVirtualUser(context, userSequence.incrementAndGet());
                  if (request.thinkTimeMillis() > 0) {
                    Thread.sleep(request.thinkTimeMillis());
                  }
                } catch (InterruptedException e) {
                  Thread.currentThread().interrupt();
                  return;
                } catch (Exception ignored) {
                }
              }
            });
      }
    }
  }

  private static int computeRpsForSecond(StartLoadRequest request, int second, int targetRps) {
    if ("DEADLINE_SURGE".equalsIgnoreCase(request.shape())) {
      long deadlineSeconds = longSetting(request.settings(), "deadlineSeconds", 60L);
      long surgeBefore = longSetting(request.settings(), "surgeStartBeforeDeadlineSeconds", 20L);
      long normalRps = longSetting(request.settings(), "normalRps", Math.max(1L, targetRps / 5));
      long peakRps = longSetting(request.settings(), "peakRps", targetRps);
      long surgeStart = Math.max(0L, deadlineSeconds - surgeBefore);
      if (second >= surgeStart && second < deadlineSeconds) {
        return (int) Math.max(1L, peakRps);
      }
      return (int) Math.max(1L, normalRps);
    }
    if (request.rampSeconds() > 0 && second < request.rampSeconds()) {
      double ratio = (double) (second + 1) / request.rampSeconds();
      return Math.max(1, (int) Math.round(targetRps * ratio));
    }
    return targetRps;
  }

  private static String resolveHoldPhase(StartLoadRequest request) {
    return "DEADLINE_SURGE".equalsIgnoreCase(request.shape()) ? "SURGE" : "HOLD";
  }

  private static long longSetting(Map<String, Object> settings, String key, long defaultValue) {
    if (settings == null) {
      return defaultValue;
    }
    Object raw = settings.get(key);
    if (raw instanceof Number number) {
      return number.longValue();
    }
    return defaultValue;
  }

  private void postSecondMetrics(
      UUID runId, int second, String phase, SecondBucket.BucketSnapshot snapshot) {
    long total =
        snapshot.success() + snapshot.rejected() + snapshot.contention() + snapshot.failure();
    double errorRate = total == 0 ? 0.0 : (double) snapshot.failure() / total;
    double rejectionRate = total == 0 ? 0.0 : (double) snapshot.rejected() / total;
    double contentionRate = total == 0 ? 0.0 : (double) snapshot.contention() / total;

    Map<String, Object> payload =
        Map.ofEntries(
            Map.entry("runId", runId),
            Map.entry("second", second),
            Map.entry("phase", phase),
            Map.entry("faultActive", false),
            Map.entry(
                "outcomes",
                Map.of(
                    "success", snapshot.success(),
                    "rejected", snapshot.rejected(),
                    "contention", snapshot.contention(),
                    "failure", snapshot.failure())),
            Map.entry("tps", (double) total),
            Map.entry("successTps", (double) snapshot.success()),
            Map.entry(
                "latencyMillis",
                Map.of("p50", snapshot.p50(), "p95", snapshot.p95(), "p99", snapshot.p99())),
            Map.entry("errorRate", errorRate),
            Map.entry("rejectionRate", rejectionRate),
            Map.entry("contentionRate", contentionRate),
            Map.entry("activeVirtualUsers", snapshot.activeVirtualUsers()),
            Map.entry("scenario", snapshot.scenarioMetrics()));

    postJson("/internal/load-runner/runs/" + runId + "/metrics", payload);
  }

  private void postComplete(UUID runId, boolean stopped) {
    postJson("/internal/load-runner/runs/" + runId + "/complete", Map.of("stopped", stopped));
  }

  private void postJson(String path, Object body) {
    try {
      String json = MAPPER.writeValueAsString(body);
      HttpRequest request =
          HttpRequest.newBuilder(URI.create(experimentServiceUrl + path))
              .timeout(Duration.ofSeconds(3))
              .header("Content-Type", "application/json")
              .POST(HttpRequest.BodyPublishers.ofString(json))
              .build();
      controlHttpClient.send(request, HttpResponse.BodyHandlers.discarding());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    } catch (Exception ignored) {
    }
  }

  public record StartLoadRequest(
      UUID runId,
      String scenarioId,
      String axisId,
      String strategyId,
      String mode,
      String shape,
      Integer requestsPerSecond,
      int virtualUsers,
      int rampSeconds,
      int holdSeconds,
      long thinkTimeMillis,
      Map<String, Object> settings) {}

  @Getter
  @Accessors(fluent = true)
  @RequiredArgsConstructor
  private static final class ActiveRun {
    private final UUID runId;
    private final AtomicBoolean stopRequested = new AtomicBoolean(false);
    private final AtomicBoolean finished = new AtomicBoolean(false);
    private final AtomicReference<Thread> runnerThread = new AtomicReference<>();

    void requestStop() {
      stopRequested.set(true);
      Thread thread = runnerThread.get();
      if (thread != null) {
        thread.interrupt();
      }
    }
  }
}
