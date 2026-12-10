package com.example.predictor.repository;

import com.example.predictor.domain.WebPushSubscription;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface WebPushSubscriptionRepository extends JpaRepository<WebPushSubscription, Long> {

    Optional<WebPushSubscription> findByEndpoint(String endpoint);

    List<WebPushSubscription> findByUserIdIn(Collection<Long> userIds);

    @Transactional
    void deleteByEndpoint(String endpoint);
}
