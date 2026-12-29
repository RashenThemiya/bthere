package com.jobhub.config;

import lombok.extern.slf4j.Slf4j;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationState;
import org.springframework.boot.autoconfigure.flyway.FlywayMigrationStrategy;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.Arrays;

/**
 * MySQL cannot roll back DDL, so a migration that fails leaves a FAILED row in the schema history and every later
 * start refuses to migrate until "flyway repair" removes it. When such a row exists this runs repair first (which
 * only deletes failed rows and realigns checksums), then migrates as usual. Without failed rows it is a plain migrate.
 * A failed migration must not have left partial changes behind; every migration here is a single additive statement
 * or written to be re-runnable.
 */
@Slf4j
@Configuration
public class FlywayFailedMigrationRepair {
    @Bean
    FlywayMigrationStrategy repairFailedThenMigrate() {
        return flyway -> {
            repairIfFailed(flyway);
            flyway.migrate();
        };
    }

    static void repairIfFailed(Flyway flyway) {
        MigrationInfo[] failed = Arrays.stream(flyway.info().all())
                .filter(m -> m.getState() == MigrationState.FAILED).toArray(MigrationInfo[]::new);
        if (failed.length == 0) return;
        for (MigrationInfo m : failed) log.warn("Removing failed Flyway migration {} ({}) before migrating", m.getVersion(), m.getDescription());
        flyway.repair();
    }
}
