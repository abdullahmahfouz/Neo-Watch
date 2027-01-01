package com.abdullah.neowatch.controller;

import com.abdullah.neowatch.model.Asteroid;
import com.abdullah.neowatch.service.AsteroidService;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

// Triggers an on-demand pull of NASA's current NEO feed into the database. POST because it
// changes data: a link, crawler or browser prefetch must not be able to start an ingest.
//
// Gated behind X-Ingest-Key (when app.ingest-key is configured) by IngestKeyFilter, not
// here — see com.abdullah.neowatch.config.IngestKeyFilter.
@RestController
public class IngestController {

    private final AsteroidService asteroidService;

    public IngestController(AsteroidService asteroidService) {
        this.asteroidService = asteroidService;
    }

    @PostMapping("/ingest")
    public List<Asteroid> ingest() {
        return asteroidService.ingestTodayAsteroids();
    }
}
