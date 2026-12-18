package com.jobhub.config;

import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * Servers that run with {@code ddl-auto=update} and no Flyway (the dev server) never receive the column changes
 * that Hibernate cannot make: a NOT NULL column becoming nullable, or a varchar getting longer. This applies those
 * from the Flyway migrations, only when the column still has the old definition. Every change only relaxes or
 * widens a column, so it cannot lose data. Flyway environments (validate) are left alone.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
@RequiredArgsConstructor
public class UpdateModeSchemaRepair implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(UpdateModeSchemaRepair.class);

    /** table, column, make nullable, minimum varchar length (null = keep), column type, migration. */
    record Fix(String table, String column, boolean nullable, Integer length, String type, String source) {}

    static final List<Fix> FIXES = List.of(
            new Fix("bank_account_detail", "bank_id", true, null, "bigint", "V012"),
            new Fix("bank", "code", false, 20, "varchar(20)", "V011"),
            new Fix("bank_branch", "code", false, 20, "varchar(20)", "V011"),
            new Fix("wallet_withdrawal", "status", false, 24, "varchar(24)", "V013"),
            new Fix("user_device", "device_token", true, 4096, "varchar(4096)", "V019"));

    private final JdbcTemplate jdbc;
    @Value("${spring.jpa.hibernate.ddl-auto:none}") private String ddlAuto;
    @Value("${spring.flyway.enabled:false}") private boolean flyway;

    @Override
    public void run(ApplicationArguments args) {
        if (flyway || !"update".equalsIgnoreCase(ddlAuto)) return;
        String product = jdbc.execute((java.sql.Connection c) -> c.getMetaData().getDatabaseProductName());
        if (product == null || !product.toLowerCase().contains("mysql")) return;
        for (Fix fix : FIXES) {
            try {
                apply(fix);
            } catch (RuntimeException e) {
                log.warn("Schema repair skipped for {}.{}: {}", fix.table(), fix.column(), e.getClass().getSimpleName());
            }
        }
    }

    void apply(Fix fix) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT IS_NULLABLE, DATA_TYPE, CHARACTER_MAXIMUM_LENGTH FROM information_schema.COLUMNS "
                        + "WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ? AND COLUMN_NAME = ?",
                fix.table(), fix.column());
        if (rows.isEmpty()) return;
        var row = rows.get(0);
        // Only touch the column type the migration expects, so a MODIFY can never shorten a wider type.
        String baseType = fix.type().replaceAll("\\(.*", "");
        if (!baseType.equalsIgnoreCase(String.valueOf(row.get("DATA_TYPE")))) return;
        Number lengthBefore = (Number) row.get("CHARACTER_MAXIMUM_LENGTH");
        if (fix.length() != null && lengthBefore != null && lengthBefore.longValue() > fix.length()) return;
        boolean nullableNow = "YES".equals(row.get("IS_NULLABLE"));
        Number lengthNow = (Number) row.get("CHARACTER_MAXIMUM_LENGTH");
        boolean needsNull = fix.nullable() && !nullableNow;
        boolean needsLength = fix.length() != null && "varchar".equals(row.get("DATA_TYPE"))
                && lengthNow != null && lengthNow.longValue() < fix.length();
        if (!needsNull && !needsLength) return;
        // Never tightens: a column that is nullable today stays nullable.
        String definition = fix.type() + (fix.nullable() || nullableNow ? " NULL" : " NOT NULL");
        jdbc.execute("ALTER TABLE `" + fix.table() + "` MODIFY COLUMN `" + fix.column() + "` " + definition);
        log.info("Schema repair: {}.{} -> {} ({})", fix.table(), fix.column(), definition, fix.source());
    }
}
