package lab.traffic.experiment;

import lab.traffic.contract.model.EndReason;
import lab.traffic.contract.model.RunState;

/** 실험을 지금 끝내야 할 때(취소 · 킬 스위치 · 단계 실패) 실행 흐름을 빠져나오는 신호. 정리는 RunExecutor 가 한다. */
final class RunEnded extends RuntimeException {

  private final RunState state;
  private final EndReason reason;

  RunEnded(RunState state, EndReason.CodeEnum code, String message) {
    super(message, null, false, false);
    this.state = state;
    this.reason = new EndReason(code).message(message);
  }

  static RunEnded failed(EndReason.CodeEnum code, String message) {
    return new RunEnded(RunState.FAILED, code, message);
  }

  RunState state() {
    return state;
  }

  EndReason reason() {
    return reason;
  }
}
