package lab.traffic.ticketing.internal;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Function;
import java.util.function.Supplier;
import lab.traffic.contract.model.TaskState;
import lab.traffic.contract.model.VerifyResult;

/** 실험 하나의 상태. prepare 를 받아들일 때 만들고 reset 이 끝나면 버린다. */
public final class Run {

  /** 요청 하나가 걸릴 수 있는 시간(커넥션 대기 + 락 대기)보다 넉넉하다. */
  private static final Duration DRAIN_LIMIT = Duration.ofSeconds(15);

  private final UUID id;
  private final RunPlan plan;

  /** 정리에 실패한 앞 실험. 거기서 처리 중이던 요청까지 끝나야 테이블을 비울 수 있다. */
  private volatile Run unfinished;

  private volatile AsyncTask prepare;
  private volatile boolean cancelled;
  private volatile RunMetrics metrics;
  private volatile RunMonitor monitor;
  private volatile AsyncTask verify;
  private volatile VerifyResult verifyResult;

  /** 쓰는 것은 {@link RunLifecycle} 의 락 안에서만 한다. */
  private volatile AsyncTask reset;

  private final AtomicInteger inFlight = new AtomicInteger();
  private volatile boolean closed;
  private volatile boolean soldOut;
  private final LongAdder holdResponses = new LongAdder();

  Run(UUID id, RunPlan plan, Run unfinished) {
    this.id = id;
    this.plan = plan;
    this.unfinished = unfinished;
  }

  public UUID id() {
    return id;
  }

  public RunPlan plan() {
    return plan;
  }

  public RunMetrics metrics() {
    return metrics;
  }

  AsyncTask prepare() {
    return prepare;
  }

  void startPrepare(Runnable body) {
    prepare = AsyncTask.start("prepare", id, body);
  }

  /** 준비를 그만두게 한다. JDBC 호출 중인 스레드를 끊지 않고, 준비 작업이 다음 확인 지점에서 스스로 멈춘다. */
  void cancel() {
    cancelled = true;
  }

  boolean isCancelled() {
    return cancelled;
  }

  boolean isPrepared() {
    return prepare.is(TaskState.SUCCEEDED) && !cancelled;
  }

  /** 준비의 마지막 단계. 이 뒤로 만료 작업이 돈다. */
  void activate(RunMetrics runMetrics, Function<Run, RunMonitor> startMonitor) {
    metrics = runMetrics;
    monitor = startMonitor.apply(this);
  }

  /**
   * 요청 하나를 받는다. true 를 돌려줬으면 꼭 {@link #leave()} 를 부른다.
   *
   * <p>세기만 하고 요청끼리 기다리게 하지 않는다. 먼저 세고 나서 닫혔는지 보므로, 닫는 쪽({@link #closeToRequests()})이 0 을 본 뒤에는 새로
   * 들어오는 요청이 없다.
   */
  boolean enter() {
    inFlight.incrementAndGet();
    if (closed || !isPrepared()) {
      inFlight.decrementAndGet();
      return false;
    }
    return true;
  }

  public void leave() {
    inFlight.decrementAndGet();
  }

  /** 새 요청을 받지 않고, 처리 중인 요청이 커밋하고 나가기를 기다린다. */
  void closeToRequests() {
    closed = true;
    if (!Waiting.until(() -> inFlight.get() == 0, DRAIN_LIMIT)) {
      throw new IllegalStateException(
          "처리 중인 요청 " + inFlight.get() + "건이 " + DRAIN_LIMIT.toSeconds() + "초 안에 끝나지 않았다");
    }
  }

  /** 이 실험(과 정리하지 못한 앞 실험)이 더는 DB 에 쓰지 않게 한다. 돌아온 뒤에 지운 행은 다시 생기지 않는다. */
  void quiesce() {
    quiescePrevious();
    try {
      closeToRequests();
    } finally {
      if (monitor != null) {
        monitor.stop(DRAIN_LIMIT);
      }
    }
  }

  void quiescePrevious() {
    Run previous = unfinished;
    if (previous != null) {
      previous.quiesce();
      unfinished = null;
    }
  }

  void removeMetrics() {
    if (metrics != null) {
      metrics.remove();
    }
  }

  RunMonitor monitor() {
    return monitor;
  }

  AsyncTask verify() {
    return verify;
  }

  void startVerify(Supplier<VerifyResult> body) {
    verify = AsyncTask.start("verify", id, () -> verifyResult = body.get());
  }

  VerifyResult verifyResult() {
    return verifyResult;
  }

  /** 정리를 시작하지 않았으면 null. */
  AsyncTask reset() {
    return reset;
  }

  void startReset(Runnable body) {
    reset = AsyncTask.start("reset", id, body);
  }

  /** 모든 좌석이 확정됐는지. 최대 1초 늦게 안다. 한 번 매진이면 계속 매진이다. */
  public boolean isSoldOut() {
    return soldOut;
  }

  void markSoldOut() {
    soldOut = true;
  }

  /** 점유 성공(201)으로 답할 때마다 센다. */
  public void countHoldResponse() {
    holdResponses.increment();
  }

  long holdResponses() {
    return holdResponses.sum();
  }
}
