package lab.traffic.ticketing.internal;

import java.util.List;
import lab.traffic.contract.model.FieldError;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;

/** 시나리오 계약의 오류 응답(RFC 9457). */
final class Problems {

  private Problems() {}

  static ErrorResponseException notFound(String detail) {
    return problem(HttpStatus.NOT_FOUND, detail, List.of());
  }

  static ErrorResponseException conflict(String detail) {
    return problem(HttpStatus.CONFLICT, detail, List.of());
  }

  static ErrorResponseException invalid(List<FieldError> errors) {
    // experiment-service 는 본문을 그대로 종료 사유에 넣는다. detail 만 봐도 무엇이 틀렸는지 알 수 있게 한다.
    String detail =
        String.join("; ", errors.stream().map(e -> e.getField() + ": " + e.getMessage()).toList());
    return problem(HttpStatus.BAD_REQUEST, detail, errors);
  }

  private static ErrorResponseException problem(
      HttpStatus status, String detail, List<FieldError> errors) {
    ProblemDetail body = ProblemDetail.forStatusAndDetail(status, detail);
    if (!errors.isEmpty()) {
      body.setProperty("errors", errors);
    }
    return new ErrorResponseException(status, body, null);
  }
}
