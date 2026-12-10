package com.example.predictor.repository;

import com.example.predictor.domain.WebPushKey;
import org.springframework.data.jpa.repository.JpaRepository;

public interface WebPushKeyRepository extends JpaRepository<WebPushKey, Short> {
}
