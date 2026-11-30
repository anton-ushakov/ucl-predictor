package com.example.predictor.repository;

import com.example.predictor.domain.GroupRound;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface GroupRoundRepository extends JpaRepository<GroupRound, Long> {

    Optional<GroupRound> findByGroupIdAndRoundKey(Long groupId, LocalDate roundKey);

    List<GroupRound> findByGroupIdAndRoundKeyBetweenOrderByRoundKeyAsc(Long groupId,
                                                                      LocalDate from,
                                                                      LocalDate to);

    List<GroupRound> findByGroupIdOrderByRoundKeyDesc(Long groupId);

    boolean existsByGroupIdAndRoundKey(Long groupId, LocalDate roundKey);

    /** Тур, собранный автоматически: «CL:5» — пятый тур Лиги чемпионов, «TOP:14» — топ-матчи. */
    Optional<GroupRound> findByGroupIdAndSourceKey(Long groupId, String sourceKey);

    /** Туры группы, созданные автосоставом с такой пометкой: «TOP:» — подборка топ-матчей. */
    List<GroupRound> findByGroupIdAndSourceKeyStartingWithOrderByRoundKeyAsc(Long groupId,
                                                                            String prefix);
}
