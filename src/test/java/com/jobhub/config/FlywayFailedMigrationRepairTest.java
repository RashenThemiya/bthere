package com.jobhub.config;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationInfoService;
import org.flywaydb.core.api.MigrationState;
import org.junit.jupiter.api.Test;

import static org.mockito.Mockito.*;

class FlywayFailedMigrationRepairTest {
    private static Flyway flywayWith(MigrationState... states) {
        var flyway = mock(Flyway.class);
        var info = mock(MigrationInfoService.class);
        MigrationInfo[] all = new MigrationInfo[states.length];
        for (int i = 0; i < states.length; i++) { all[i] = mock(MigrationInfo.class); when(all[i].getState()).thenReturn(states[i]); }
        when(info.all()).thenReturn(all);
        when(flyway.info()).thenReturn(info);
        return flyway;
    }

    @Test void repairsOnlyWhenAMigrationFailed() {
        var failed = flywayWith(MigrationState.SUCCESS, MigrationState.FAILED);
        new FlywayFailedMigrationRepair().repairFailedThenMigrate().migrate(failed);
        var order = inOrder(failed);
        order.verify(failed).repair();
        order.verify(failed).migrate();

        var clean = flywayWith(MigrationState.SUCCESS, MigrationState.PENDING);
        new FlywayFailedMigrationRepair().repairFailedThenMigrate().migrate(clean);
        verify(clean, never()).repair();
        verify(clean).migrate();
    }
}
