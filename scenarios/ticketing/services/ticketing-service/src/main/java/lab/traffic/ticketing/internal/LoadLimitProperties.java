package lab.traffic.ticketing.internal;

import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * 실험 하나가 낼 수 있는 부하의 상한. 점유 요청이 초당 약 840건일 때 gateway 와 이 서비스가 무너져 재시작 전까지 회복되지 않았다(baseline.md
 * §6.1). 기본값은 그 측정으로 정한 임시 값이고, 한계를 다시 잴 때는 infra/config-repo/ticketing-service.yml 에서 푼다. 모두 1
 * 이상이다.
 *
 * @param maxRequestsPerSecond 초당 도착하는 사람 수
 * @param maxHoldRequestsPerSecond 모두가 {@code reselectLimit} 번까지 다시 고를 때의 초당 점유 요청 수
 * @param maxVirtualUsers 가상 사용자 수 고정의 인원
 * @param minThinkTimeMillis 가상 사용자 수 고정의 요청 간격 하한
 */
@Validated
@ConfigurationProperties("ticketing.load-limit")
record LoadLimitProperties(
    @Min(1) @DefaultValue("200") int maxRequestsPerSecond,
    @Min(1) @DefaultValue("400") int maxHoldRequestsPerSecond,
    @Min(1) @DefaultValue("100") int maxVirtualUsers,
    @Min(1) @DefaultValue("1000") int minThinkTimeMillis) {}
