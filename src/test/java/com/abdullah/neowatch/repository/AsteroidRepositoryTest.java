package com.abdullah.neowatch.repository;

import com.abdullah.neowatch.controller.NoOpCacheManagerConfig;
import com.abdullah.neowatch.model.Asteroid;
import com.abdullah.neowatch.model.CloseApproach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

// Runs the JPQL queries AsteroidService relies on for duplicate and orphan cleanup against a
// real (in-memory H2) database, since a mocked repository can't catch a broken query.
@DataJpaTest
@Import(NoOpCacheManagerConfig.class)
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:neowatch-repo;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.jpa.show-sql=false",
})
class AsteroidRepositoryTest {

    @Autowired
    private AsteroidRepository asteroidRepository;
    @Autowired
    private CloseApproachRepository closeApproachRepository;

    private Asteroid saveAsteroid(String nasaId) {
        Asteroid asteroid = new Asteroid();
        asteroid.setNasaId(nasaId);
        asteroid.setName("Object " + nasaId);
        asteroid.setIsPotentiallyHazardous(true);
        return asteroidRepository.save(asteroid);
    }

    private void saveApproach(Asteroid asteroid, LocalDate date) {
        CloseApproach approach = new CloseApproach();
        approach.setAsteroid(asteroid);
        approach.setApproachDate(date);
        approach.setRelativeVelocityKmh(40_000.0);
        closeApproachRepository.save(approach);
    }

    @Test
    void findsOnlyNasaIdsThatHaveMoreThanOneRow() {
        saveAsteroid("111");
        saveAsteroid("222");
        saveAsteroid("222");

        assertEquals(List.of("222"), asteroidRepository.findDuplicateNasaIds());
    }

    @Test
    void returnsDuplicateRowsOldestFirst() {
        Asteroid first = saveAsteroid("333");
        Asteroid second = saveAsteroid("333");

        List<Asteroid> rows = asteroidRepository.findByNasaIdOrderByIdAsc("333");

        assertEquals(List.of(first.getId(), second.getId()), rows.stream().map(Asteroid::getId).toList());
    }

    @Test
    void findsAsteroidsWithNoCloseApproachLeft() {
        Asteroid withApproach = saveAsteroid("444");
        saveApproach(withApproach, LocalDate.now());
        Asteroid orphan = saveAsteroid("555");

        List<Asteroid> orphans = asteroidRepository.findWithoutApproaches();

        assertEquals(List.of(orphan.getId()), orphans.stream().map(Asteroid::getId).toList());
    }

    @Test
    void deletesApproachesForOneAsteroidOnly() {
        Asteroid keep = saveAsteroid("666");
        Asteroid drop = saveAsteroid("666");
        saveApproach(keep, LocalDate.now());
        saveApproach(drop, LocalDate.now());

        closeApproachRepository.deleteByAsteroid(drop);

        assertEquals(1, closeApproachRepository.findByAsteroidId(keep.getId()).size());
        assertEquals(0, closeApproachRepository.findByAsteroidId(drop.getId()).size());
    }
}
