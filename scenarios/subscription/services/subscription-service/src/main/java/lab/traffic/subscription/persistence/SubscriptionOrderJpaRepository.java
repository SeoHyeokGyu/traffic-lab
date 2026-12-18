package lab.traffic.subscription.persistence;

import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

interface SubscriptionOrderJpaRepository extends JpaRepository<SubscriptionOrderEntity, UUID> {}
