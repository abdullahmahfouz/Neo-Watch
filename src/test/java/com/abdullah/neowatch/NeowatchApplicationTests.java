package com.abdullah.neowatch;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

// Boots the full application context against an in-memory H2 database with caching off, so this
// runs on a fresh clone with no Postgres, Redis or NASA key configured. Production still uses
// the real datasource/Redis settings in application.properties.
@SpringBootTest(properties = {
        "nasa.api.key=test-key",
        "spring.datasource.url=jdbc:h2:mem:neowatch;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.jpa.show-sql=false",
        "spring.cache.type=none",
        "spring.data.redis.host=localhost",
        "spring.data.redis.port=6379",
        "spring.data.redis.password=",
})
class NeowatchApplicationTests {

	@Test
	void contextLoads() {
	}

}
