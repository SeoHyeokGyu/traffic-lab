package lab.traffic.subscription.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import lab.traffic.subscription.domain.ActiveRunContext;
import lab.traffic.subscription.domain.AllocationRecord;
import lab.traffic.subscription.domain.SubscriptionOrder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;

class SubscriptionRepositoryTest {

  private SubscriptionRoundJpaRepository roundJpaRepository;
  private SubscriptionOrderJpaRepository orderJpaRepository;
  private JdbcClient jdbcClient;
  private JdbcTemplate jdbcTemplate;
  private SubscriptionRepository repository;

  @BeforeEach
  void setUp() {
    roundJpaRepository = mock(SubscriptionRoundJpaRepository.class);
    orderJpaRepository = mock(SubscriptionOrderJpaRepository.class);
    jdbcClient = mock(JdbcClient.class);
    jdbcTemplate = mock(JdbcTemplate.class);
    repository =
        new SubscriptionRepository(
            roundJpaRepository, orderJpaRepository, jdbcClient, jdbcTemplate);
  }

  @Test
  void createsRoundSavesOrderAndHandlesBatchAndDelete() {
    UUID runId = UUID.randomUUID();
    ActiveRunContext ctx =
        new ActiveRunContext(
            runId,
            "direct-db",
            "single-batch",
            1000L,
            100L,
            10_000L,
            OffsetDateTime.now().plusSeconds(60),
            10L,
            3,
            100,
            100,
            100L,
            100,
            4);

    repository.createRound(ctx);
    verify(roundJpaRepository).save(any(SubscriptionRoundEntity.class));

    SubscriptionOrder order =
        new SubscriptionOrder(
            UUID.randomUUID(), runId, "user-1", 5L, 50_000L, OffsetDateTime.now());
    repository.save(order);
    verify(orderJpaRepository).save(any(SubscriptionOrderEntity.class));

    repository.saveBatch(List.of());
    verify(jdbcTemplate, never()).batchUpdate(anyString(), anyList(), anyInt(), any());

    repository.saveBatch(List.of(order));
    verify(jdbcTemplate, times(1)).batchUpdate(anyString(), anyList(), anyInt(), any());

    AllocationRecord allocation =
        new AllocationRecord(
            order.subscriptionId(),
            runId,
            "user-1",
            5L,
            3L,
            50_000L,
            20_000L,
            OffsetDateTime.now());
    repository.saveAllocationsBatch(List.of());
    repository.saveAllocationsBatch(List.of(allocation));
    verify(jdbcTemplate, times(2)).batchUpdate(anyString(), anyList(), anyInt(), any());

    JdbcClient.StatementSpec spec = mock(JdbcClient.StatementSpec.class);
    @SuppressWarnings("unchecked")
    JdbcClient.MappedQuerySpec<SubscriptionOrder> mapped = mock(JdbcClient.MappedQuerySpec.class);
    when(jdbcClient.sql(anyString())).thenReturn(spec);
    when(spec.param(anyString(), any())).thenReturn(spec);
    when(spec.query(any(RowMapper.class))).thenReturn(mapped);
    when(mapped.list()).thenReturn(List.of(order));

    assertThat(repository.findOrdersByRunId(runId)).containsExactly(order);

    repository.deleteByRunId(runId);
    verify(spec, times(3)).update();
  }
}
