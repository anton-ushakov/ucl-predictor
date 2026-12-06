package com.example.predictor.repository;

import com.example.predictor.domain.StandingRowEntity;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface StandingRowRepository extends JpaRepository<StandingRowEntity, Long> {

    List<StandingRowEntity> findByCompetitionIdOrderByGroupLabelAscPositionAsc(Long competitionId);

    List<StandingRowEntity> findByCompetitionIdIn(List<Long> competitionIds);

    void deleteByCompetitionId(Long competitionId);

    /**
     * Названия команд из турнирных таблиц. В таблице стоят все команды турнира, а в наших
     * матчах — только те, чьи игры попали в загруженное окно, поэтому словарю нужны и эти.
     */
    @Query("select distinct r.teamExternalId, r.teamName from StandingRowEntity r "
            + "where r.teamName is not null")
    List<Object[]> findAllTeamIdsAndNames();

    /** Команды из таблиц с турниром таблицы: по нему узнаём страну клуба. */
    @Query("select distinct r.teamName, r.competitionId from StandingRowEntity r "
            + "where r.teamName is not null")
    List<Object[]> findTeamNamesAndCompetitions();
}
