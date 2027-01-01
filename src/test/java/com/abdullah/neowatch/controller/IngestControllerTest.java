package com.abdullah.neowatch.controller;

import java.util.List;

import org.junit.jupiter.api.Test;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.abdullah.neowatch.config.WebConfig;
import com.abdullah.neowatch.model.Asteroid;
import com.abdullah.neowatch.service.AsteroidService;

@WebMvcTest(IngestController.class)
@Import({NoOpCacheManagerConfig.class, WebConfig.class})
@TestPropertySource(properties = {"app.ingest-key=", "app.allowed-origins=http://localhost:5173"})
class IngestControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private AsteroidService asteroidService;

    @Test
    void ingestTriggersTheServiceAndReturnsWhatItSaved() throws Exception {
        Asteroid asteroid = new Asteroid();
        asteroid.setId(1L);
        asteroid.setNasaId("2101955");
        when(asteroidService.ingestTodayAsteroids()).thenReturn(List.of(asteroid));

        mockMvc.perform(post("/ingest"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].nasaId").value("2101955"));

        verify(asteroidService, times(1)).ingestTodayAsteroids();
    }

    @Test
    void getNoLongerTriggersAnIngest() throws Exception {
        mockMvc.perform(get("/ingest"))
                .andExpect(status().isMethodNotAllowed());

        verifyNoInteractions(asteroidService);
    }

    @Test
    void corsAllowsPostOnlyOnIngest() throws Exception {
        mockMvc.perform(preflight("/ingest"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", "http://localhost:5173"));

        mockMvc.perform(preflight("/api/neo/dashboard"))
                .andExpect(status().isForbidden());
    }

    @Test
    void corsRejectsAPostFromAnotherSite() throws Exception {
        mockMvc.perform(post("/ingest").header("Origin", "https://evil.example"))
                .andExpect(status().isForbidden());

        verifyNoInteractions(asteroidService);
    }

    private static MockHttpServletRequestBuilder preflight(String path) {
        return options(path)
                .header("Origin", "http://localhost:5173")
                .header("Access-Control-Request-Method", "POST")
                .header("Access-Control-Request-Headers", "X-Ingest-Key");
    }
}
