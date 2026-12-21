package app.storage.config;

import app.storage.catalog.*;
import app.storage.identity.Grants;
import app.storage.volume.*;
import java.util.UUID;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Configuration
@EnableScheduling
class VolumeConfig {
    @Bean ObjectsVolume volume(PairLease lease) { return new ObjectsVolume(lease); }

    @Bean PairLease lease(JdbcTemplate sql, PlatformTransactionManager manager, Catalog tree, Grants grants)
            throws Exception {
        var lease = new PairLease(false);
        try {
            if (!EnvironmentHealth.valid(sql, lease)) throw new IllegalStateException();
            lease.bind(sql.queryForObject("select volume_id from store_info", UUID.class));
            Recovery.verify(sql, new TransactionTemplate(manager), lease, tree, grants, false);
            return lease;
        } catch (Exception failure) {
            lease.close();
            throw new IllegalStateException("Storage verification failed: " + failure.getClass().getSimpleName());
        }
    }
}
