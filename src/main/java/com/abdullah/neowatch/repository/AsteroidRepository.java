package com.abdullah.neowatch.repository;

import com.abdullah.neowatch.model.Asteroid;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.List;

// Spring Data JPA repository for Asteroid rows: the findAll/save/etc. CRUD methods come free
// from JpaRepository, and the three methods below are added for AsteroidService's lookups.
public interface AsteroidRepository extends JpaRepository<Asteroid, Long> {
    // Used by AsteroidService to check "have we already saved this asteroid?" before inserting,
    // so re-running /ingest updates the existing row instead of creating a duplicate. Returns a
    // list (oldest row first) rather than an Optional: nasaId has no unique constraint, and if a
    // duplicate ever slips in, an Optional lookup throws IncorrectResultSizeDataAccessException
    // and takes the whole ingest down with it.
    List<Asteroid> findByNasaIdOrderByIdAsc(String nasaId);

    // NASA ids that currently have more than one row, so AsteroidService can merge them back to
    // one before an ingest runs
    @Query("select a.nasaId from Asteroid a group by a.nasaId having count(a) > 1")
    List<String> findDuplicateNasaIds();

    // Asteroids left with no close approach once old approaches are pruned — nothing in the UI
    // can show them (no date, no energy estimate), so AsteroidService deletes them too
    @Query("select a from Asteroid a where not exists (select ca.id from CloseApproach ca where ca.asteroid = a)")
    List<Asteroid> findWithoutApproaches();

    // Postgres transaction-scoped advisory lock: true if this transaction now holds it, false if
    // another one does. Released automatically on commit/rollback. AsteroidService takes it at
    // the start of an ingest so two ingests (e.g. the midnight job firing on two app instances at
    // once) can't both insert the same new asteroid.
    @Query(value = "select pg_try_advisory_xact_lock(:key)", nativeQuery = true)
    boolean tryAcquireAdvisoryLock(@Param("key") long key);

    // Derived query: Spring Data reads the method name and builds
    // "where is_potentially_hazardous = true" from it, no @Query needed
    List<Asteroid> findByIsPotentiallyHazardousTrue();

    // Asteroid has no direct link to its close approaches (CloseApproach owns that FK), so this
    // starts from CloseApproach and walks back to the asteroid it belongs to
    @Query("select distinct ca.asteroid from CloseApproach ca where ca.approachDate between :start and :end")
    List<Asteroid> findWithApproachBetween(@Param("start") LocalDate start, @Param("end") LocalDate end);
}
