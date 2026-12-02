package com.example.predictor.repository;

import com.example.predictor.domain.AppError;
import java.time.Instant;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface AppErrorRepository extends JpaRepository<AppError, Long> {

    /** Сколько одинаковых падений уже прислали за последние сутки: по ним и судим о частоте. */
    @Query("SELECT count(e) FROM AppError e WHERE e.message = :message AND e.createdAt >= :since")
    long countSame(String message, Instant since);
}
