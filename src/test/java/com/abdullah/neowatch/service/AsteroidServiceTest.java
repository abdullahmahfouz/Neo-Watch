package com.abdullah.neowatch.service;

import com.abdullah.neowatch.client.NasaClient;
import com.abdullah.neowatch.dto.DashboardRow;
import com.abdullah.neowatch.model.Asteroid;
import com.abdullah.neowatch.model.CloseApproach;
import com.abdullah.neowatch.model.RiskSnapshot;
import com.abdullah.neowatch.repository.AsteroidRepository;
import com.abdullah.neowatch.repository.CloseApproachRepository;
import com.abdullah.neowatch.repository.RiskSnapshotRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

// calculateImpactEnergyMt() is pure and needs no mocks; everything else touches the NASA client
// or a repository, so those methods are exercised with Mockito mocks instead of a real Spring
// context.
@ExtendWith(MockitoExtension.class)
class AsteroidServiceTest {

    @Mock
    private NasaClient nasaClient;
    @Mock
    private AsteroidRepository asteroidRepository;
    @Mock
    private CloseApproachRepository closeApproachRepository;
    @Mock
    private RiskSnapshotRepository riskSnapshotRepository;

    private AsteroidService newService() {
        return new AsteroidService(nasaClient, asteroidRepository, closeApproachRepository, riskSnapshotRepository);
    }

    @Test
    void biggerAndFasterMeansHigherEnergy() {
        AsteroidService asteroidService = newService();

        Asteroid small = new Asteroid();
        small.setEstimatedDiameterMinKm(0.1);
        small.setEstimatedDiameterMaxKm(0.1);
        CloseApproach slow = new CloseApproach();
        slow.setRelativeVelocityKmh(20_000.0);
        slow.setMissDistanceKm(10_000.0);

        Asteroid big = new Asteroid();
        big.setEstimatedDiameterMinKm(1.0);
        big.setEstimatedDiameterMaxKm(1.0);
        CloseApproach fast = new CloseApproach();
        fast.setRelativeVelocityKmh(50_000.0);
        fast.setMissDistanceKm(10_000.0);

        double smallSlowEnergy = asteroidService.calculateImpactEnergyMt(small, slow);
        double bigFastEnergy = asteroidService.calculateImpactEnergyMt(big, fast);

        assertTrue(bigFastEnergy > smallSlowEnergy);
    }

    @Test
    void impactEnergyIsIndependentOfMissDistance() {
        AsteroidService asteroidService = newService();
        Asteroid asteroid = new Asteroid();
        asteroid.setEstimatedDiameterMinKm(0.2);
        asteroid.setEstimatedDiameterMaxKm(0.4);

        CloseApproach closeCall = new CloseApproach();
        closeCall.setRelativeVelocityKmh(50_000.0);
        closeCall.setMissDistanceKm(10_000.0);

        CloseApproach farCall = new CloseApproach();
        farCall.setRelativeVelocityKmh(50_000.0);
        farCall.setMissDistanceKm(1_000_000.0);

        // Kinetic energy depends on mass and speed, not on how close this particular
        // recorded pass happened to be
        assertEquals(
                asteroidService.calculateImpactEnergyMt(asteroid, closeCall),
                asteroidService.calculateImpactEnergyMt(asteroid, farCall),
                1e-9);
    }

    @Test
    void matchesTheStatedFormula() {
        AsteroidService asteroidService = newService();
        Asteroid asteroid = new Asteroid();
        asteroid.setEstimatedDiameterMinKm(2.0);
        asteroid.setEstimatedDiameterMaxKm(2.0); // average = 2.0 km

        CloseApproach closeApproach = new CloseApproach();
        closeApproach.setRelativeVelocityKmh(3600.0); // = 1,000 m/s
        closeApproach.setMissDistanceKm(500.0); // irrelevant to impact energy

        // E = 1/2 * (density * volume) * v^2, density = 3,000 kg/m^3, radius = 1,000 m,
        // volume = 4/3 * pi * r^3, v = 1,000 m/s, converted from J to Mt TNT
        // (1 Mt TNT = 4.184e15 J)
        double radiusM = 1000.0;
        double volumeM3 = (4.0 / 3.0) * Math.PI * Math.pow(radiusM, 3);
        double massKg = 3000.0 * volumeM3;
        double expectedJoules = 0.5 * massKg * 1000.0 * 1000.0;
        double expectedMt = expectedJoules / 4.184e15;

        assertEquals(expectedMt, asteroidService.calculateImpactEnergyMt(asteroid, closeApproach), 0.01);
    }

    // Physics regression test: kinetic energy is proportional to v^2, so doubling velocity with
    // mass held constant should quadruple the energy estimate.
    @Test
    void doublingVelocityQuadruplesEnergy() {
        AsteroidService asteroidService = newService();
        Asteroid asteroid = new Asteroid();
        asteroid.setEstimatedDiameterMinKm(0.5);
        asteroid.setEstimatedDiameterMaxKm(0.5);

        CloseApproach baseline = new CloseApproach();
        baseline.setRelativeVelocityKmh(20_000.0);
        CloseApproach doubledVelocity = new CloseApproach();
        doubledVelocity.setRelativeVelocityKmh(40_000.0);

        double baselineEnergy = asteroidService.calculateImpactEnergyMt(asteroid, baseline);
        double doubledEnergy = asteroidService.calculateImpactEnergyMt(asteroid, doubledVelocity);

        assertEquals(4.0, doubledEnergy / baselineEnergy, 1e-9);
    }

    // Physics regression test: mass is proportional to r^3 (and so to diameter^3), so doubling
    // diameter with velocity held constant should scale mass by 8x, and therefore energy by 8x.
    @Test
    void doublingDiameterOctuplesEnergy() {
        AsteroidService asteroidService = newService();
        Asteroid baselineAsteroid = new Asteroid();
        baselineAsteroid.setEstimatedDiameterMinKm(0.5);
        baselineAsteroid.setEstimatedDiameterMaxKm(0.5);
        Asteroid doubledDiameterAsteroid = new Asteroid();
        doubledDiameterAsteroid.setEstimatedDiameterMinKm(1.0);
        doubledDiameterAsteroid.setEstimatedDiameterMaxKm(1.0);

        CloseApproach approach = new CloseApproach();
        approach.setRelativeVelocityKmh(30_000.0);

        double baselineEnergy = asteroidService.calculateImpactEnergyMt(baselineAsteroid, approach);
        double doubledEnergy = asteroidService.calculateImpactEnergyMt(doubledDiameterAsteroid, approach);

        assertEquals(8.0, doubledEnergy / baselineEnergy, 1e-9);
    }

    @Test
    void zeroVelocityMeansZeroEnergyNotNull() {
        AsteroidService asteroidService = newService();
        Asteroid asteroid = new Asteroid();
        asteroid.setEstimatedDiameterMinKm(0.5);
        asteroid.setEstimatedDiameterMaxKm(0.5);
        CloseApproach stationary = new CloseApproach();
        stationary.setRelativeVelocityKmh(0.0);

        assertEquals(0.0, asteroidService.calculateImpactEnergyMt(asteroid, stationary), 1e-12);
    }

    @Test
    void missingDiameterReturnsNullInsteadOfThrowing() {
        AsteroidService asteroidService = newService();
        Asteroid asteroid = new Asteroid(); // estimatedDiameterMinKm/MaxKm left null
        CloseApproach approach = new CloseApproach();
        approach.setRelativeVelocityKmh(20_000.0);

        assertNull(asteroidService.calculateImpactEnergyMt(asteroid, approach));
    }

    @Test
    void missingVelocityReturnsNullInsteadOfThrowing() {
        AsteroidService asteroidService = newService();
        Asteroid asteroid = new Asteroid();
        asteroid.setEstimatedDiameterMinKm(0.5);
        asteroid.setEstimatedDiameterMaxKm(0.5);
        CloseApproach approach = new CloseApproach(); // relativeVelocityKmh left null

        assertNull(asteroidService.calculateImpactEnergyMt(asteroid, approach));
    }

    @Test
    void negativeDiameterReturnsNull() {
        AsteroidService asteroidService = newService();
        Asteroid asteroid = new Asteroid();
        asteroid.setEstimatedDiameterMinKm(-0.5);
        asteroid.setEstimatedDiameterMaxKm(0.5);
        CloseApproach approach = new CloseApproach();
        approach.setRelativeVelocityKmh(20_000.0);

        assertNull(asteroidService.calculateImpactEnergyMt(asteroid, approach));
    }

    @Test
    void negativeVelocityReturnsNull() {
        AsteroidService asteroidService = newService();
        Asteroid asteroid = new Asteroid();
        asteroid.setEstimatedDiameterMinKm(0.5);
        asteroid.setEstimatedDiameterMaxKm(0.5);
        CloseApproach approach = new CloseApproach();
        approach.setRelativeVelocityKmh(-20_000.0);

        assertNull(asteroidService.calculateImpactEnergyMt(asteroid, approach));
    }

    // Builds one fetched Asteroid (as NasaClient.fetchTodayAsteroids() would return it) with a
    // single close approach attached, ready to feed into ingestTodayAsteroids().
    private Asteroid fetchedAsteroidWithApproach(String nasaId, LocalDate approachDate) {
        Asteroid fetched = new Asteroid();
        fetched.setNasaId(nasaId);
        fetched.setName("Bennu");
        fetched.setEstimatedDiameterMinKm(0.2);
        fetched.setEstimatedDiameterMaxKm(0.4);
        fetched.setIsPotentiallyHazardous(true);

        CloseApproach approach = new CloseApproach();
        approach.setAsteroid(fetched);
        approach.setApproachDate(approachDate);
        approach.setMissDistanceKm(10_000.0);
        approach.setRelativeVelocityKmh(50_000.0);
        approach.setOrbitingBody("Earth");
        fetched.getCloseApproaches().add(approach);

        return fetched;
    }

    @Test
    void ingestInsertsNewAsteroidAndRecordsAnImpactEnergySnapshot() {
        AsteroidService asteroidService = newService();
        LocalDate approachDate = LocalDate.of(2026, 8, 22);
        Asteroid fetched = fetchedAsteroidWithApproach("2101955", approachDate);

        when(nasaClient.fetchTodayAsteroids()).thenReturn(List.of(fetched));
        when(asteroidRepository.tryAcquireAdvisoryLock(AsteroidService.INGEST_LOCK_KEY)).thenReturn(true);
        when(asteroidRepository.findByNasaIdOrderByIdAsc("2101955")).thenReturn(List.of());
        when(asteroidRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(closeApproachRepository.findByAsteroidAndApproachDate(any(), any())).thenReturn(Optional.empty());
        when(closeApproachRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        List<Asteroid> saved = asteroidService.ingestTodayAsteroids();

        assertEquals(1, saved.size());
        assertEquals("2101955", saved.get(0).getNasaId());
        assertEquals("Bennu", saved.get(0).getName());

        ArgumentCaptor<RiskSnapshot> snapshotCaptor = ArgumentCaptor.forClass(RiskSnapshot.class);
        verify(riskSnapshotRepository).save(snapshotCaptor.capture());

        // Matches fetchedAsteroidWithApproach's diameter (avg 0.3 km) and velocity (50,000 km/h)
        Asteroid equivalentAsteroid = new Asteroid();
        equivalentAsteroid.setEstimatedDiameterMinKm(0.2);
        equivalentAsteroid.setEstimatedDiameterMaxKm(0.4);
        CloseApproach equivalentApproach = new CloseApproach();
        equivalentApproach.setRelativeVelocityKmh(50_000.0);
        equivalentApproach.setMissDistanceKm(10_000.0);
        double expected = asteroidService.calculateImpactEnergyMt(equivalentAsteroid, equivalentApproach);

        assertEquals(expected, snapshotCaptor.getValue().getImpactEnergyMt(), 0.0001);
    }

    @Test
    void ingestUpdatesExistingAsteroidInsteadOfInsertingADuplicate() {
        AsteroidService asteroidService = newService();
        LocalDate approachDate = LocalDate.of(2026, 8, 22);
        Asteroid fetched = fetchedAsteroidWithApproach("2101955", approachDate);

        Asteroid existing = new Asteroid();
        existing.setId(42L);
        existing.setNasaId("2101955");

        when(nasaClient.fetchTodayAsteroids()).thenReturn(List.of(fetched));
        when(asteroidRepository.tryAcquireAdvisoryLock(AsteroidService.INGEST_LOCK_KEY)).thenReturn(true);
        when(asteroidRepository.findByNasaIdOrderByIdAsc("2101955")).thenReturn(List.of(existing));
        when(asteroidRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(closeApproachRepository.findByAsteroidAndApproachDate(any(), any())).thenReturn(Optional.empty());
        when(closeApproachRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        List<Asteroid> saved = asteroidService.ingestTodayAsteroids();

        assertEquals(1, saved.size());
        assertEquals(42L, saved.get(0).getId());
        assertEquals("Bennu", saved.get(0).getName());
        verify(asteroidRepository, times(1)).save(any());
    }

    @Test
    void ingestUpdatesExistingApproachInsteadOfInsertingADuplicate() {
        AsteroidService asteroidService = newService();
        LocalDate approachDate = LocalDate.of(2026, 8, 22);
        Asteroid fetched = fetchedAsteroidWithApproach("2101955", approachDate);

        CloseApproach existingApproach = new CloseApproach();
        existingApproach.setId(7L);

        when(nasaClient.fetchTodayAsteroids()).thenReturn(List.of(fetched));
        when(asteroidRepository.tryAcquireAdvisoryLock(AsteroidService.INGEST_LOCK_KEY)).thenReturn(true);
        when(asteroidRepository.findByNasaIdOrderByIdAsc("2101955")).thenReturn(List.of());
        when(asteroidRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(closeApproachRepository.findByAsteroidAndApproachDate(any(), any())).thenReturn(Optional.of(existingApproach));
        when(closeApproachRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        asteroidService.ingestTodayAsteroids();

        ArgumentCaptor<CloseApproach> approachCaptor = ArgumentCaptor.forClass(CloseApproach.class);
        verify(closeApproachRepository).save(approachCaptor.capture());
        assertEquals(7L, approachCaptor.getValue().getId());
        assertEquals(approachDate, approachCaptor.getValue().getApproachDate());
    }

    @Test
    void getHazardousAsteroidsDelegatesToTheRepository() {
        AsteroidService asteroidService = newService();
        List<Asteroid> hazardous = List.of(new Asteroid());
        when(asteroidRepository.findByIsPotentiallyHazardousTrue()).thenReturn(hazardous);

        assertSame(hazardous, asteroidService.getHazardousAsteroids());
    }

    @Test
    void getUpcomingAsteroidsQueriesASevenDayWindowFromToday() {
        AsteroidService asteroidService = newService();
        List<Asteroid> upcoming = List.of(new Asteroid());
        when(asteroidRepository.findWithApproachBetween(any(), any())).thenReturn(upcoming);

        List<Asteroid> result = asteroidService.getUpcomingAsteroids();

        assertSame(upcoming, result);
        ArgumentCaptor<LocalDate> startCaptor = ArgumentCaptor.forClass(LocalDate.class);
        ArgumentCaptor<LocalDate> endCaptor = ArgumentCaptor.forClass(LocalDate.class);
        verify(asteroidRepository).findWithApproachBetween(startCaptor.capture(), endCaptor.capture());
        assertEquals(startCaptor.getValue().plusDays(7), endCaptor.getValue());
    }

    @Test
    void getApproachHistoryDelegatesToTheRepository() {
        AsteroidService asteroidService = newService();
        List<CloseApproach> history = List.of(new CloseApproach());
        when(closeApproachRepository.findByAsteroidId(1L)).thenReturn(history);

        assertSame(history, asteroidService.getApproachHistory(1L));
    }

    @Test
    void getImpactEnergyReturnsTheHighestEnergyOfMultipleApproaches() {
        AsteroidService asteroidService = newService();
        Asteroid asteroid = new Asteroid();
        asteroid.setEstimatedDiameterMinKm(1.0);
        asteroid.setEstimatedDiameterMaxKm(1.0);

        CloseApproach slowApproach = new CloseApproach();
        slowApproach.setRelativeVelocityKmh(1_000.0);
        slowApproach.setMissDistanceKm(10_000.0);

        CloseApproach fastApproach = new CloseApproach();
        fastApproach.setRelativeVelocityKmh(5_000.0);
        fastApproach.setMissDistanceKm(100.0);

        when(asteroidRepository.findById(1L)).thenReturn(Optional.of(asteroid));
        when(closeApproachRepository.findByAsteroidId(1L)).thenReturn(List.of(slowApproach, fastApproach));

        double expected = asteroidService.calculateImpactEnergyMt(asteroid, fastApproach);
        assertEquals(expected, asteroidService.getImpactEnergyMt(1L), 1e-9);
    }

    @Test
    void getImpactEnergySkipsApproachesThatCannotBeComputed() {
        AsteroidService asteroidService = newService();
        Asteroid asteroid = new Asteroid();
        asteroid.setEstimatedDiameterMinKm(1.0);
        asteroid.setEstimatedDiameterMaxKm(1.0);

        CloseApproach missingVelocity = new CloseApproach(); // relativeVelocityKmh left null
        CloseApproach validApproach = new CloseApproach();
        validApproach.setRelativeVelocityKmh(5_000.0);

        when(asteroidRepository.findById(1L)).thenReturn(Optional.of(asteroid));
        when(closeApproachRepository.findByAsteroidId(1L)).thenReturn(List.of(missingVelocity, validApproach));

        double expected = asteroidService.calculateImpactEnergyMt(asteroid, validApproach);
        assertEquals(expected, asteroidService.getImpactEnergyMt(1L), 1e-9);
    }

    @Test
    void getImpactEnergyThrowsWhenTheAsteroidDoesNotExist() {
        AsteroidService asteroidService = newService();
        when(asteroidRepository.findById(99L)).thenReturn(Optional.empty());

        assertThrows(NoSuchElementException.class, () -> asteroidService.getImpactEnergyMt(99L));
        verify(closeApproachRepository, never()).findByAsteroidId(anyLong());
    }

    @Test
    void getImpactEnergyHistoryDelegatesToTheRepository() {
        AsteroidService asteroidService = newService();
        List<RiskSnapshot> history = List.of(new RiskSnapshot());
        when(riskSnapshotRepository.findByAsteroidIdOrderByCalculatedAtAsc(1L)).thenReturn(history);

        assertSame(history, asteroidService.getImpactEnergyHistory(1L));
    }

    // --- Duplicate / orphan handling (the live dashboard was listing the same asteroid twice,
    // plus dozens of "0.00 Mt, no approach" rows) ---

    private Asteroid row(long id, String nasaId) {
        Asteroid asteroid = new Asteroid();
        asteroid.setId(id);
        asteroid.setNasaId(nasaId);
        asteroid.setName("Row " + id);
        asteroid.setEstimatedDiameterMinKm(0.2);
        asteroid.setEstimatedDiameterMaxKm(0.4);
        asteroid.setIsPotentiallyHazardous(true);
        return asteroid;
    }

    private CloseApproach approachOn(Asteroid asteroid, LocalDate date) {
        CloseApproach approach = new CloseApproach();
        approach.setAsteroid(asteroid);
        approach.setApproachDate(date);
        approach.setRelativeVelocityKmh(50_000.0);
        approach.setMissDistanceKm(1_000_000.0);
        return approach;
    }

    @Test
    void ingestSkipsWhenAnotherIngestHoldsTheLock() {
        AsteroidService asteroidService = newService();
        when(asteroidRepository.tryAcquireAdvisoryLock(AsteroidService.INGEST_LOCK_KEY)).thenReturn(false);

        List<Asteroid> saved = asteroidService.ingestTodayAsteroids();

        assertTrue(saved.isEmpty());
        verifyNoInteractions(nasaClient, closeApproachRepository, riskSnapshotRepository);
        verify(asteroidRepository, never()).save(any());
    }

    @Test
    void ingestRemovesDuplicateRowsAndKeepsTheOldest() {
        AsteroidService asteroidService = newService();
        Asteroid oldest = row(1739L, "3183851");
        Asteroid duplicate = row(1740L, "3183851");

        when(asteroidRepository.tryAcquireAdvisoryLock(AsteroidService.INGEST_LOCK_KEY)).thenReturn(true);
        when(asteroidRepository.findDuplicateNasaIds()).thenReturn(List.of("3183851"));
        when(asteroidRepository.findByNasaIdOrderByIdAsc("3183851")).thenReturn(List.of(oldest, duplicate));
        when(nasaClient.fetchTodayAsteroids()).thenReturn(List.of());

        asteroidService.ingestTodayAsteroids();

        verify(riskSnapshotRepository).deleteByAsteroid(duplicate);
        verify(closeApproachRepository).deleteByAsteroid(duplicate);
        verify(asteroidRepository).delete(duplicate);
        verify(asteroidRepository, never()).delete(oldest);
    }

    @Test
    void ingestUpdatesTheOldestRowWhenDuplicatesStillExist() {
        AsteroidService asteroidService = newService();
        Asteroid fetched = fetchedAsteroidWithApproach("2101955", LocalDate.of(2026, 8, 22));
        Asteroid oldest = row(10L, "2101955");
        Asteroid newer = row(11L, "2101955");

        when(asteroidRepository.tryAcquireAdvisoryLock(AsteroidService.INGEST_LOCK_KEY)).thenReturn(true);
        when(nasaClient.fetchTodayAsteroids()).thenReturn(List.of(fetched));
        // Before this fix the lookup returned an Optional, which throws on two rows and failed
        // the whole ingest; now it must pick the oldest row and carry on.
        when(asteroidRepository.findByNasaIdOrderByIdAsc("2101955")).thenReturn(List.of(oldest, newer));
        when(asteroidRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(closeApproachRepository.findByAsteroidAndApproachDate(any(), any())).thenReturn(Optional.empty());
        when(closeApproachRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        List<Asteroid> saved = asteroidService.ingestTodayAsteroids();

        assertEquals(1, saved.size());
        assertEquals(10L, saved.get(0).getId());
    }

    @Test
    void ingestPrunesAsteroidsLeftWithNoApproaches() {
        AsteroidService asteroidService = newService();
        Asteroid fetched = fetchedAsteroidWithApproach("2101955", LocalDate.now());
        Asteroid orphan = row(1L, "2221455");

        when(asteroidRepository.tryAcquireAdvisoryLock(AsteroidService.INGEST_LOCK_KEY)).thenReturn(true);
        when(nasaClient.fetchTodayAsteroids()).thenReturn(List.of(fetched));
        when(asteroidRepository.findByNasaIdOrderByIdAsc("2101955")).thenReturn(List.of());
        when(asteroidRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(closeApproachRepository.findByAsteroidAndApproachDate(any(), any())).thenReturn(Optional.empty());
        when(closeApproachRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(asteroidRepository.findWithoutApproaches()).thenReturn(List.of(orphan));

        asteroidService.ingestTodayAsteroids();

        verify(riskSnapshotRepository).deleteByAsteroid(orphan);
        verify(asteroidRepository).deleteAll(List.of(orphan));
    }

    @Test
    void ingestDoesNotPruneWhenTheFeedCameBackEmpty() {
        AsteroidService asteroidService = newService();
        when(asteroidRepository.tryAcquireAdvisoryLock(AsteroidService.INGEST_LOCK_KEY)).thenReturn(true);
        when(nasaClient.fetchTodayAsteroids()).thenReturn(List.of());

        asteroidService.ingestTodayAsteroids();

        verify(asteroidRepository, never()).findWithoutApproaches();
        verify(closeApproachRepository, never()).deleteByApproachDateBefore(any());
    }

    @Test
    void dashboardSkipsAsteroidsWithNoRecordedApproach() {
        AsteroidService asteroidService = newService();
        Asteroid withApproach = row(1L, "A");
        Asteroid stale = row(2L, "B");

        when(asteroidRepository.findWithApproachBetween(any(), any())).thenReturn(List.of(withApproach));
        when(asteroidRepository.findByIsPotentiallyHazardousTrue()).thenReturn(List.of(withApproach, stale));
        when(closeApproachRepository.findByAsteroidId(1L)).thenReturn(List.of(approachOn(withApproach, LocalDate.now())));
        when(closeApproachRepository.findByAsteroidId(2L)).thenReturn(List.of());

        List<DashboardRow> rows = asteroidService.getDashboardRows();

        assertEquals(1, rows.size());
        assertEquals("A", rows.get(0).asteroid().getNasaId());
        assertTrue(rows.get(0).impactEnergyMt() > 0);
    }

    @Test
    void dashboardShowsEachNasaObjectOnceEvenIfTheDatabaseHasDuplicates() {
        AsteroidService asteroidService = newService();
        Asteroid first = row(1739L, "3183851");
        Asteroid duplicate = row(1740L, "3183851");

        when(asteroidRepository.findWithApproachBetween(any(), any())).thenReturn(List.of(first, duplicate));
        when(asteroidRepository.findByIsPotentiallyHazardousTrue()).thenReturn(List.of(first, duplicate));
        when(closeApproachRepository.findByAsteroidId(1739L))
                .thenReturn(List.of(approachOn(first, LocalDate.now().plusDays(5))));

        List<DashboardRow> rows = asteroidService.getDashboardRows();

        assertEquals(1, rows.size());
        assertEquals(1739L, rows.get(0).asteroid().getId());
        assertFalse(rows.get(0).approach() == null);
    }
}
