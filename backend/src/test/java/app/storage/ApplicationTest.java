package app.storage;

import app.storage.config.EnvironmentHealth;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import static org.junit.jupiter.api.Assertions.assertEquals;

@SpringBootTest
@ActiveProfiles("test")
class ApplicationTest {
    @org.springframework.test.context.bean.override.mockito.MockitoBean
    app.storage.volume.PairLease lease;
    @Autowired EnvironmentHealth health;

    @Test void processIsLive() {
        assertEquals(204, health.live().getStatusCode().value());
    }

    @Test void unavailableDatabaseIsNotReady() {
        assertEquals(503, health.ready().getStatusCode().value());
    }
}
