package com.todayfish.backend.collection.batch;

import com.todayfish.backend.config.TestcontainersConfig;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import static org.junit.jupiter.api.Assertions.*;

@DataJpaTest
@ActiveProfiles("test")
@Import(TestcontainersConfig.class)
@AutoConfigureTestDatabase(
        replace = AutoConfigureTestDatabase.Replace.NONE
)
public class CollectionBatchRepositoryTest {

    @Autowired
    private CollectionBatchRepository repository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void Repository_빈이_정상적으로_등록된다() {
        assertNotNull(repository);
    }

    @Test
    void 테스트용_PostgreSQL에_연결한다() {
        String database = jdbcTemplate.queryForObject(
                "SELECT current_database()",
                String.class
        );

        assertEquals("todayfish_test", database);
    }

    @Test
    void Flyway_마이그레이션이_정상적으로_작동한다() {
        Boolean success = jdbcTemplate.queryForObject("""
                SELECT success
                FROM flyway_schema_history
                WHERE version = '1'
                """, Boolean.class);

        assertEquals(Boolean.TRUE, success);
    }
}
