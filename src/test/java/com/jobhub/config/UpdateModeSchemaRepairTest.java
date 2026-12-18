package com.jobhub.config;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class UpdateModeSchemaRepairTest {
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final UpdateModeSchemaRepair repair = new UpdateModeSchemaRepair(jdbc);

    private void column(String table, String column, String nullable, String type, Long length) {
        Map<String, Object> row = new HashMap<>();
        row.put("IS_NULLABLE", nullable);
        row.put("DATA_TYPE", type);
        row.put("CHARACTER_MAXIMUM_LENGTH", length);
        when(jdbc.queryForList(anyString(), eq(table), eq(column))).thenReturn(List.of(row));
    }

    private UpdateModeSchemaRepair.Fix fix(String table) {
        return UpdateModeSchemaRepair.FIXES.stream().filter(f -> f.table().equals(table)).findFirst().orElseThrow();
    }

    @Test
    void makesBankIdNullableWhenStillNotNull() {
        column("bank_account_detail", "bank_id", "NO", "bigint", null);
        repair.apply(fix("bank_account_detail"));
        verify(jdbc).execute("ALTER TABLE `bank_account_detail` MODIFY COLUMN `bank_id` bigint NULL");
    }

    @Test
    void leavesAlreadyNullableBankIdAlone() {
        column("bank_account_detail", "bank_id", "YES", "bigint", null);
        repair.apply(fix("bank_account_detail"));
        verify(jdbc, never()).execute(anyString());
    }

    @Test
    void widensShortVarcharAndKeepsNotNull() {
        column("wallet_withdrawal", "status", "NO", "varchar", 20L);
        repair.apply(fix("wallet_withdrawal"));
        verify(jdbc).execute("ALTER TABLE `wallet_withdrawal` MODIFY COLUMN `status` varchar(24) NOT NULL");
    }

    @Test
    void neverTightensANullableColumn() {
        column("bank", "code", "YES", "varchar", 10L);
        repair.apply(fix("bank"));
        verify(jdbc).execute("ALTER TABLE `bank` MODIFY COLUMN `code` varchar(20) NULL");
    }

    @Test
    void neverShortensAWiderOrDifferentType() {
        column("user_device", "device_token", "NO", "text", 65535L);
        repair.apply(fix("user_device"));
        column("bank", "code", "NO", "varchar", 50L);
        repair.apply(fix("bank"));
        verify(jdbc, never()).execute(anyString());
    }

    @Test
    void skipsMissingColumn() {
        when(jdbc.queryForList(anyString(), anyString(), anyString())).thenReturn(List.of());
        repair.apply(fix("bank_branch"));
        verify(jdbc, never()).execute(anyString());
    }
}
