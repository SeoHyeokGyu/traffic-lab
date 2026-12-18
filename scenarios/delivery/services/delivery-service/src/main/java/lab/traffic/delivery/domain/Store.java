package lab.traffic.delivery.domain;

/** 데이터 모델 §4.1 {@code store} 행 한 건. */
public record Store(
    String storeId,
    String name,
    String category,
    boolean open,
    int minOrderAmount,
    int deliveryFee) {}
