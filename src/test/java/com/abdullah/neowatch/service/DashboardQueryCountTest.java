package com.abdullah.neowatch.service;

import com.abdullah.neowatch.client.NasaClient;
import com.abdullah.neowatch.controller.NoOpCacheManagerConfig;
import com.abdullah.neowatch.dto.DashboardRow;
import com.abdullah.neowatch.model.Asteroid;
import com.abdullah.neowatch.model.CloseApproach;
import com.abdullah.neowatch.repository.AsteroidRepository;
import com.abdullah.neowatch.repository.CloseApproachRepository;
import com.abdullah.neowatch.repository.RiskSnapshotRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;

// The dashboard used to run one close-approach query per asteroid. Counts the SQL statements
// Hibernate really sends (on H2), which a mocked repository can't show.
@DataJpaTest
@Import(NoOpCacheManagerConfig.class)
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:neowatch-dashboard;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "spring.jpa.show-sql=false",
        "spring.jpa.properties.hibernate.generate_statistics=true",
})
class DashboardQueryCountTest {

    @Autowired
    private AsteroidRepository asteroidRepository;
    @Autowired
    private CloseApproachRepository closeApproachRepository;
    @Autowired
    private RiskSnapshotRepository riskSnapshotRepository;
    @Autowired
    private EntityManager entityManager;
    @Autowired
    private EntityManagerFactory entityManagerFactory;

    @Test
    void queryCountDoesNotGrowWithTheNumberOfAsteroids() {
        saveAsteroids(2);
        long queriesForTwo = countDashboardQueries(2);

        saveAsteroids(48);
        long queriesForFifty = countDashboardQueries(50);

        assertEquals(queriesForTwo, queriesForFifty);
        assertEquals(3, queriesForFifty); // upcoming, hazardous, and every approach at once
    }

    @Test
    void eachRowStillGetsItsOwnNextApproachAndHighestEnergy() {
        LocalDate today = LocalDate.now();
        Asteroid upcoming = saveAsteroid("upcoming");
        saveApproach(upcoming, today.minusDays(2), 90_000.0);
        saveApproach(upcoming, today.plusDays(5), 20_000.0);
        saveApproach(upcoming, today.plusDays(1), 30_000.0);
        Asteroid past = saveAsteroid("past");
        saveApproach(past, today.minusDays(6), 40_000.0);
        saveApproach(past, today.minusDays(3), 10_000.0);
        saveAsteroid("no-approach");

        List<DashboardRow> rows = newService().getDashboardRows();

        assertEquals(List.of("upcoming", "past"), rows.stream().map(r -> r.asteroid().getNasaId()).toList());
        assertEquals(today.plusDays(1), rows.get(0).approach().getApproachDate());
        assertEquals(energy(upcoming, 90_000.0), rows.get(0).impactEnergyMt(), 1e-9);
        assertEquals(today.minusDays(3), rows.get(1).approach().getApproachDate());
        assertEquals(energy(past, 40_000.0), rows.get(1).impactEnergyMt(), 1e-9);
    }

    private AsteroidService newService() {
        return new AsteroidService(mock(NasaClient.class), asteroidRepository, closeApproachRepository,
                riskSnapshotRepository);
    }

    private long countDashboardQueries(int expectedRows) {
        entityManager.flush();
        entityManager.clear();
        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();
        assertEquals(expectedRows, newService().getDashboardRows().size());
        return statistics.getPrepareStatementCount();
    }

    private double energy(Asteroid asteroid, double velocityKmh) {
        CloseApproach approach = new CloseApproach();
        approach.setRelativeVelocityKmh(velocityKmh);
        return newService().calculateImpactEnergyMt(asteroid, approach);
    }

    private void saveAsteroids(int count) {
        for (int i = 0; i < count; i++) {
            Asteroid asteroid = saveAsteroid("asteroid-" + asteroidRepository.count());
            saveApproach(asteroid, LocalDate.now().plusDays(1), 40_000.0);
        }
    }

    private Asteroid saveAsteroid(String nasaId) {
        Asteroid asteroid = new Asteroid();
        asteroid.setNasaId(nasaId);
        asteroid.setEstimatedDiameterMinKm(0.2);
        asteroid.setEstimatedDiameterMaxKm(0.4);
        asteroid.setIsPotentiallyHazardous(true);
        return asteroidRepository.save(asteroid);
    }

    private void saveApproach(Asteroid asteroid, LocalDate date, double velocityKmh) {
        CloseApproach approach = new CloseApproach();
        approach.setAsteroid(asteroid);
        approach.setApproachDate(date);
        approach.setRelativeVelocityKmh(velocityKmh);
        closeApproachRepository.save(approach);
    }
}
