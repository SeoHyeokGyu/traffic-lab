package lab.traffic.externalmock;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class PaymentControllerTest {

  private final PaymentController controller = new PaymentController();

  @Test
  void firstApprovalIsCreatedAndRetryIsIdempotent() {
    var runId = UUID.randomUUID();
    controller.resetRun(runId);
    var orderId = UUID.randomUUID();

    var first =
        controller.approve(
            orderId.toString(), new PaymentController.ApproveRequest(orderId, 15_000));
    assertThat(first.getStatusCode()).isEqualTo(HttpStatus.CREATED);

    var retry =
        controller.approve(
            orderId.toString(), new PaymentController.ApproveRequest(orderId, 15_000));
    assertThat(retry.getStatusCode()).isEqualTo(HttpStatus.OK);

    var payments = controller.list(runId);
    assertThat(payments).hasSize(1);
    assertThat(payments.getFirst().orderId()).isEqualTo(orderId);
  }

  @Test
  void voidWithoutPriorApprovalIsRecordedAndLaterApprovalIsRejected() {
    var runId = UUID.randomUUID();
    controller.resetRun(runId);
    var orderId = UUID.randomUUID();

    var voidResponse = controller.voidOrCancel(orderId.toString());
    assertThat(voidResponse.getBody().wasApproved()).isFalse();

    var lateApproval =
        controller.approve(
            orderId.toString(), new PaymentController.ApproveRequest(orderId, 15_000));
    assertThat(lateApproval.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
  }

  @Test
  void voidAfterApprovalCancelsIt() {
    var runId = UUID.randomUUID();
    controller.resetRun(runId);
    var orderId = UUID.randomUUID();
    controller.approve(orderId.toString(), new PaymentController.ApproveRequest(orderId, 15_000));

    var voidResponse = controller.voidOrCancel(orderId.toString());

    assertThat(voidResponse.getBody().wasApproved()).isTrue();
  }

  @Test
  void resetRunRemovesOnlyThatRunsRecords() {
    var runA = UUID.randomUUID();
    var runB = UUID.randomUUID();
    controller.resetRun(runA);
    controller.approve(
        UUID.randomUUID().toString(), new PaymentController.ApproveRequest(UUID.randomUUID(), 1));
    controller.resetRun(runB);
    controller.approve(
        UUID.randomUUID().toString(), new PaymentController.ApproveRequest(UUID.randomUUID(), 1));

    controller.resetRun(runA);

    assertThat(controller.list(runA)).isEmpty();
    assertThat(controller.list(runB)).hasSize(1);
  }

  @Test
  void resetRunClearsAFaultLeftArmedByAnAbortedRun() {
    var abortedRun = UUID.randomUUID();
    controller.resetRun(abortedRun);
    controller.applyFault(new PaymentController.FaultRequest(abortedRun, 100));
    // 이 실험은 장애를 해제하지 않고 그대로 끝났다(abort·kill switch). 다음 실험의 prepare 가 resetRun 을 부른다.

    var nextRun = UUID.randomUUID();
    controller.resetRun(nextRun);
    var orderId = UUID.randomUUID();
    var response =
        controller.approve(
            orderId.toString(), new PaymentController.ApproveRequest(orderId, 15_000));

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
  }
}
