package app.storage.config;

import app.storage.volume.PairLease;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public record EnvironmentHealth(JdbcTemplate jdbc, PairLease lease) {
    static boolean valid(JdbcTemplate sql, PairLease lease) {
        return sql.queryForObject("show server_version_num", Integer.class) / 10000 == 18
                && lease.matches(sql.queryForObject("select volume_id from store_info", UUID.class));
    }

    @GetMapping("/internal/live")
    public ResponseEntity<Void> live() {
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/internal/ready")
    public ResponseEntity<Void> ready() {
        try {
            lease.requireHealthy();
            if (valid(jdbc, lease)) return live();
        } catch (RuntimeException unavailable) {
            // No connection details in the response.
        }
        return ResponseEntity.status(503).build();
    }
}
