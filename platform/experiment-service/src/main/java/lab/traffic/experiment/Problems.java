package lab.traffic.experiment;

import java.util.List;
import lab.traffic.contract.model.FieldError;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;

/** 실험 API 의 오류 응답(RFC 9457). */
final class Problems {

  private Problems() {}

  static ErrorResponseException problem(HttpStatus status, String detail) {
    return new ErrorResponseException(
        status, ProblemDetail.forStatusAndDetail(status, detail), null);
  }

  /** 설정 검사를 통과하지 못했을 때의 400. 화면이 항목별로 보여줄 수 있게 errors 를 넣는다. */
  static ErrorResponseException invalid(List<FieldError> errors) {
    // 5.1 의 Problems 와 같다. detail 만 봐도 무엇이 틀렸는지 알 수 있게 한다.
    String detail =
        errors.isEmpty()
            ? "실험 설정이 올바르지 않습니다."
            : String.join(
                "; ", errors.stream().map(e -> e.getField() + ": " + e.getMessage()).toList());
    ProblemDetail body = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, detail);
    body.setProperty("errors", errors);
    return new ErrorResponseException(HttpStatus.BAD_REQUEST, body, null);
  }
}
