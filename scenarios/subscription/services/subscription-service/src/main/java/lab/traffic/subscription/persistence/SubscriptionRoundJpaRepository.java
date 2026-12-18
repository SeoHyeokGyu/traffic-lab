package lab.traffic.subscription.persistence;

import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

interface SubscriptionRoundJpaRepository extends JpaRepository<SubscriptionRoundEntity, UUID> {}
