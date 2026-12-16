package com.jobhub.service.provider;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import java.sql.*;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;

class ProviderEvidenceMigrationMysqlTest {
    @Test void realMysqlAppliesVersionedSubmissionAuthRevisionAndRetentionMigrations() throws Exception {
        String configured=System.getenv("EVIDENCE_TEST_MYSQL_URL");
        Assumptions.assumeTrue(configured!=null,"Disposable local MySQL not requested");
        if(!configured.matches("jdbc:mysql://127\\.0\\.0\\.1:33119/carehub_test(?:\\?.*)?")) throw new IllegalArgumentException("Only the isolated local MySQL test server is allowed");
        String schema="carehub_migration_test_"+UUID.randomUUID().toString().replace("-","").substring(0,8);
        String base="jdbc:mysql://127.0.0.1:33119/";
        try(var control=DriverManager.getConnection(base,"root",""); var command=control.createStatement()) {
            command.execute("CREATE DATABASE "+schema);
            try {
                try(var connection=DriverManager.getConnection(base+schema,"root",""); var sql=connection.createStatement()) {
                    sql.execute("CREATE TABLE provider_service_option(provider_option_id BIGINT PRIMARY KEY)");
                    sql.execute("CREATE TABLE user_session(session_id BIGINT PRIMARY KEY)");
                    sql.execute("CREATE TABLE `user`(user_id BIGINT PRIMARY KEY)");
                    sql.execute("INSERT INTO `user`(user_id) VALUES(1)");
                    sql.execute("CREATE TABLE verification_token(type VARCHAR(255),token_hash VARCHAR(255))");
                    sql.execute("CREATE TABLE notification(notification_id BIGINT PRIMARY KEY,user_id BIGINT,audience VARCHAR(20),event_id BIGINT,created_at DATETIME(6))");
                    sql.execute("CREATE TABLE user_device(device_id BIGINT PRIMARY KEY,device_token VARCHAR(255),status VARCHAR(20))");
                }
                var flyway=Flyway.configure().dataSource(base+schema,"root","").locations("filesystem:src/main/resources/db/migration")
                        .baselineOnMigrate(true).baselineVersion("14").load();
                assertThat(flyway.migrate().migrationsExecuted).isEqualTo(5);
                assertThat(flyway.migrate().migrationsExecuted).isZero(); flyway.validate();
                try(var connection=DriverManager.getConnection(base+schema,"root",""); var sql=connection.createStatement()) {
                    try(var rows=sql.executeQuery("SELECT provider_onboarding_required FROM `user` WHERE user_id=1")) { assertThat(rows.next()).isTrue(); assertThat(rows.getBoolean(1)).isFalse(); }
                    try(var tables=connection.getMetaData().getTables(schema,null,"provider_evidence_%",new String[]{"TABLE"})) { int count=0; while(tables.next()) count++; assertThat(count).isEqualTo(4); }
                }
            } finally { command.execute("DROP DATABASE "+schema); }
        }
    }
}
