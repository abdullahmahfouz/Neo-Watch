package com.abdullah.neowatch;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

// Boots the app the way production does (Flyway, then Hibernate's schema validation) against a
// real Postgres, for both databases it can meet: an empty one, and one that ddl-auto=update
// built and filled before Flyway existed. H2 can't stand in for either.
//
// Runs only when TEST_POSTGRES_URL is set (CI sets it, and fails if these tests were skipped).
// Deliberately not DB_URL, so a developer's .env can never point this at a real database. Each
// test works in its own throwaway schema and drops only that.
@EnabledIfEnvironmentVariable(named = "TEST_POSTGRES_URL", matches = ".+")
class MigrationPostgresTest {

    private final String schema = "migration_test_" + UUID.randomUUID().toString().replace("-", "");
    private JdbcTemplate jdbc;

    @BeforeEach
    void createSchema() {
        jdbc = new JdbcTemplate(new DriverManagerDataSource(url(schema), username(), password()));
        jdbc.execute("create schema " + schema);
    }

    @AfterEach
    void dropSchema() {
        jdbc.execute("drop schema " + schema + " cascade");
    }

    @Test
    void buildsAnEmptyDatabaseFromTheMigrations() {
        bootApp(schema);

        assertEquals(List.of("1 SQL true"), flywayHistory());
        assertEquals(0, count("asteroid"));
    }

    @Test
    void adoptsADatabaseCreatedByDdlAutoUpdateWithoutTouchingItsRows() {
        createDatabaseAsDdlAutoUpdateDid();
        List<Map<String, Object>> columnsBefore = columns(schema);
        List<Map<String, Object>> rowsBefore = allRows();

        bootApp(schema);
        bootApp(schema); // a later restart must be a no-op too

        assertEquals(List.of("1 BASELINE true"), flywayHistory());
        assertEquals(columnsBefore, columns(schema));
        assertEquals(rowsBefore, allRows());
        assertEquals(2, count("asteroid where nasa_id = '3183851'"));
    }

    @Test
    void migrationsCreateExactlyTheSchemaHibernateGenerates() {
        bootApp(schema);
        List<Map<String, Object>> migratedColumns = columns(schema);
        List<Map<String, Object>> migratedConstraints = constraints(schema);

        jdbc.execute("drop schema " + schema + " cascade");
        jdbc.execute("create schema " + schema);
        bootApp(schema, "--spring.flyway.enabled=false", "--spring.jpa.hibernate.ddl-auto=update");

        assertEquals(columns(schema), migratedColumns);
        assertEquals(constraints(schema), migratedConstraints);
    }

    @Test
    void refusesToStartWhenAnExistingDatabaseIsMissingAColumn() {
        createDatabaseAsDdlAutoUpdateDid();
        jdbc.execute("alter table risk_snapshot drop column impact_energy_mt");
        List<Map<String, Object>> rowsBefore = allRows();

        assertThrows(Exception.class, () -> bootApp(schema));

        assertEquals(rowsBefore, allRows());
    }

    // Production's shape: tables built by Hibernate, the risk_score column left over from before
    // impact_energy_mt replaced it (update never drops columns), and two rows for one nasaId.
    private void createDatabaseAsDdlAutoUpdateDid() {
        bootApp(schema, "--spring.flyway.enabled=false", "--spring.jpa.hibernate.ddl-auto=update");
        jdbc.execute("alter table risk_snapshot add column risk_score double precision");
        jdbc.execute("insert into asteroid (nasa_id, name, is_potentially_hazardous) values "
                + "('3183851', 'first', true), ('3183851', 'duplicate', true), (null, null, null)");
        jdbc.execute("insert into close_approach (asteroid_id, approach_date, relative_velocity_kmh) "
                + "select id, date '2026-12-12', 50000 from asteroid");
        jdbc.execute("insert into risk_snapshot (asteroid_id, close_approach_id, calculated_at, risk_score) "
                + "select asteroid_id, id, timestamp '2026-12-12 00:00:00', 1.5 from close_approach");
    }

    // Everything not overridden here comes from application.properties, which is the point
    private void bootApp(String schema, String... extraArgs) {
        String[] args = Stream.concat(Stream.of(
                "--nasa.api.key=test-key",
                "--spring.datasource.url=" + url(schema),
                "--spring.datasource.username=" + username(),
                "--spring.datasource.password=" + password(),
                "--spring.jpa.show-sql=false",
                "--spring.cache.type=none",
                "--spring.data.redis.host=localhost",
                "--spring.data.redis.port=6379",
                "--spring.data.redis.password="), Stream.of(extraArgs)).toArray(String[]::new);
        try (ConfigurableApplicationContext context = new SpringApplicationBuilder(NeowatchApplication.class)
                .web(WebApplicationType.NONE).run(args)) {
            assertEquals(true, context.isRunning());
        }
    }

    private List<String> flywayHistory() {
        return jdbc.queryForList("select version || ' ' || type || ' ' || success from flyway_schema_history "
                + "order by installed_rank", String.class);
    }

    private int count(String fromClause) {
        return jdbc.queryForObject("select count(*) from " + fromClause, Integer.class);
    }

    private List<Map<String, Object>> allRows() {
        return Stream.of("asteroid", "close_approach", "risk_snapshot")
                .flatMap(table -> jdbc.queryForList("select * from " + table + " order by id").stream())
                .toList();
    }

    private List<Map<String, Object>> columns(String schema) {
        return jdbc.queryForList("select table_name, column_name, data_type, character_maximum_length, "
                + "datetime_precision, is_nullable, is_identity, identity_generation, column_default "
                + "from information_schema.columns "
                + "where table_schema = ? and table_name <> 'flyway_schema_history' "
                + "order by table_name, column_name", schema);
    }

    private List<Map<String, Object>> constraints(String schema) {
        return jdbc.queryForList("select conrelid::regclass::text as table_name, conname, "
                + "pg_get_constraintdef(oid) as definition from pg_constraint "
                + "where connamespace = ?::regnamespace and conrelid <> 0 "
                + "and conrelid::regclass::text <> 'flyway_schema_history' order by 1, 2", schema);
    }

    private static String url(String schema) {
        return System.getenv("TEST_POSTGRES_URL") + "?currentSchema=" + schema;
    }

    private static String username() {
        return System.getenv().getOrDefault("TEST_POSTGRES_USERNAME", "postgres");
    }

    private static String password() {
        return System.getenv().getOrDefault("TEST_POSTGRES_PASSWORD", "");
    }
}
