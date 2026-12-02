package com.example.predictor.repository;

import com.example.predictor.domain.FeedHealth;
import org.springframework.data.jpa.repository.JpaRepository;

public interface FeedHealthRepository extends JpaRepository<FeedHealth, String> {
}
