package lab.traffic.delivery.repository;

import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import lab.traffic.delivery.domain.Store;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** 데이터 모델 §4.1 {@code store}. */
@Repository
public class StoreRepository {

  private final JdbcClient jdbcClient;

  public StoreRepository(JdbcClient jdbcClient) {
    this.jdbcClient = jdbcClient;
  }

  public void deleteByRunId(UUID runId) {
    jdbcClient.sql("DELETE FROM store WHERE run_id = :runId").param("runId", runId).update();
  }

  /** {@code prepare}가 가게 수만큼 만든다(§4.1). 가게 ID는 {@code s-001} 형식. */
  public void createStores(UUID runId, int storeCount) {
    var now = OffsetDateTime.now();
    for (int i = 1; i <= storeCount; i++) {
      var storeId = "s-%03d".formatted(i);
      jdbcClient
          .sql(
              """
              INSERT INTO store (run_id, store_id, name, category, is_open, min_order_amount, delivery_fee, updated_at)
              VALUES (:runId, :storeId, :name, :category, true, :minOrderAmount, :deliveryFee, :updatedAt)
              """)
          .param("runId", runId)
          .param("storeId", storeId)
          .param("name", "가게 " + i)
          .param("category", "분식")
          .param("minOrderAmount", 10_000)
          .param("deliveryFee", 3_000)
          .param("updatedAt", now)
          .update();
    }
  }

  public Optional<Store> findById(UUID runId, String storeId) {
    return jdbcClient
        .sql(
            "SELECT store_id, name, category, is_open, min_order_amount, delivery_fee "
                + "FROM store WHERE run_id = :runId AND store_id = :storeId")
        .param("runId", runId)
        .param("storeId", storeId)
        .query(
            (rs, rowNum) ->
                new Store(
                    rs.getString("store_id"),
                    rs.getString("name"),
                    rs.getString("category"),
                    rs.getBoolean("is_open"),
                    rs.getInt("min_order_amount"),
                    rs.getInt("delivery_fee")))
        .optional();
  }

  /** 가상 사용자가 가게를 고르게 고른다(§4.1). */
  public String randomStoreId(int storeCount) {
    return "s-%03d".formatted(ThreadLocalRandom.current().nextInt(1, storeCount + 1));
  }
}
