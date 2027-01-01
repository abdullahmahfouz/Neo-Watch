package com.abdullah.neowatch.repository;

import com.abdullah.neowatch.model.Asteroid;
import com.abdullah.neowatch.model.CloseApproach;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

// Spring Data JPA repository for CloseApproach rows, used by AsteroidService to look up and
// dedup approaches during ingest and to serve NeoController's history endpoint.
public interface CloseApproachRepository extends JpaRepository<CloseApproach, Long> {
    // Derived query: Spring Data builds "where asteroid_id = ?" from the method name
    List<CloseApproach> findByAsteroidId(Long asteroidId);

    // Same lookup for many asteroids in one query, for the dashboard. Fetches the asteroid too:
    // it is an eager association, so otherwise each one could cost a further query to load.
    @Query("select ca from CloseApproach ca join fetch ca.asteroid where ca.asteroid.id in :asteroidIds order by ca.id")
    List<CloseApproach> findByAsteroidIds(@Param("asteroidIds") Collection<Long> asteroidIds);

    // A given asteroid shouldn't have two recorded approaches on the same date, so
    // (asteroid, approachDate) is used as the natural key for dedup on re-ingest
    Optional<CloseApproach> findByAsteroidAndApproachDate(Asteroid asteroid, LocalDate approachDate);

    // Retention: drops approaches once they fall outside the 7-day window AsteroidService
    // keeps (see AsteroidService.pruneOldData), so the table doesn't grow unbounded across daily
    // ingests. Must run after RiskSnapshotRepository's equivalent delete, since RiskSnapshot
    // holds a FK to CloseApproach.
    void deleteByApproachDateBefore(LocalDate date);

    // Used when AsteroidService removes a duplicate asteroid row; must run after
    // RiskSnapshotRepository.deleteByAsteroid for the same FK reason as above
    void deleteByAsteroid(Asteroid asteroid);
}
