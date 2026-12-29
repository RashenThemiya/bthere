package com.jobhub.service.market;

import com.jobhub.dto.market.HospitalApi.Upsert;
import com.jobhub.entity.market.Hospital;
import com.jobhub.entity.market.Market;
import com.jobhub.exception.ConflictException;
import com.jobhub.repository.market.HospitalRepository;
import com.jobhub.repository.market.MarketRepository;
import com.jobhub.service.audit.AuditService;
import org.hibernate.boot.model.naming.CamelCaseToUnderscoresNamingStrategy;
import org.hibernate.cfg.Configuration;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.FileSystemResource;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory;
import org.springframework.jdbc.datasource.init.ScriptUtils;

import java.math.BigDecimal;
import java.sql.DriverManager;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class HospitalServiceTest {
    private static final String CSV = """
            name,district,latitude,longitude,sector,category,city,sourceRef
            Ratnapura Teaching Hospital,Ratnapura,6.6828,80.3992,Government,Teaching Hospital,,MOH-1
            Embilipitiya District General Hospital,Ratnapura,6.3437,80.8496,Government,District General Hospital,,MOH-2
            Nawaloka Hospitals,Colombo,6.9180,79.8540,Private / non-government,,Colombo 02,PHSRC-9
            Asiri Central Hospital,Colombo,6.9233,79.8650,PRIVATE,,,PHSRC-10
            Broken Row,Colombo,,79.86,Government,,,X-1
            Ratnapura Teaching Hospital,Ratnapura,6.6828,80.3992,Government,,,MOH-1B
            """;

    private void withService(Consumer<HospitalService> body) {
        try (var factory = new Configuration().addAnnotatedClass(Hospital.class)
                .setPhysicalNamingStrategy(new CamelCaseToUnderscoresNamingStrategy())
                .setProperty("hibernate.connection.driver_class", "org.h2.Driver")
                .setProperty("hibernate.connection.url", "jdbc:h2:mem:" + UUID.randomUUID())
                .setProperty("hibernate.hbm2ddl.auto", "create-drop").buildSessionFactory(); var em = factory.createEntityManager()) {
            em.getTransaction().begin();
            var repo = new JpaRepositoryFactory(em).getRepository(HospitalRepository.class);
            var markets = mock(MarketRepository.class);
            when(markets.findById(1L)).thenReturn(Optional.of(new Market()));
            body.accept(new HospitalService(repo, markets, mock(AuditService.class)));
            em.getTransaction().rollback();
        }
    }

    @Test void importThenPickByDistrictSearchAllAndNearby() {
        withService(s -> {
            var result = s.importCsv(1L, 1L, CSV);
            assertThat(result.created()).isEqualTo(4);
            assertThat(result.rejected()).isEqualTo(2);
            assertThat(result.errors()).anyMatch(e -> e.contains("Line 6") && e.contains("latitude"))
                    .anyMatch(e -> e.contains("Line 7") && e.contains("twice"));

            assertThat(s.districts(1L)).extracting("district", "hospitalCount")
                    .containsExactly(tuple("Colombo", 2L), tuple("Ratnapura", 2L));
            // District first, then typing narrows inside that district only.
            assertThat(s.search(1L, "ratnapura", null, null, null, null, 0, 200).getContent()).extracting("name")
                    .containsExactly("Embilipitiya District General Hospital", "Ratnapura Teaching Hospital");
            assertThat(s.search(1L, "Ratnapura", "teach", null, null, null, 0, 200).getContent()).extracting("name")
                    .containsExactly("Ratnapura Teaching Hospital");
            assertThat(s.search(1L, "Colombo", "teach", null, null, null, 0, 200).getContent()).isEmpty();
            // All of Sri Lanka.
            assertThat(s.search(1L, null, "hospital", null, null, null, 0, 200).getTotalElements()).isEqualTo(4);
            // Map pin near Colombo Fort: nearest first, with distance; Ratnapura is outside 10 km.
            var near = s.search(1L, null, null, new BigDecimal("6.9271"), new BigDecimal("79.8612"), 10.0, 0, 200).getContent();
            assertThat(near).extracting("name").containsExactly("Asiri Central Hospital", "Nawaloka Hospitals");
            assertThat(near.get(0).distanceKm()).isLessThan(near.get(1).distanceKm());
            assertThat(near.get(1).sector()).isEqualTo("PRIVATE");
        });
    }

    @Test void adminCanRenameMoveAndDeactivateAndReimportUpdatesInPlace() {
        withService(s -> {
            s.importCsv(1L, 1L, CSV);
            var h = s.search(1L, "Colombo", "nawaloka", null, null, null, 0, 10).getContent().get(0);
            var moved = s.update(1L, h.hospitalId(), new Upsert(1L, "Nawaloka Hospital", "Colombo", "Colombo 02", "PRIVATE",
                    null, new BigDecimal("6.9185"), new BigDecimal("79.8545"), "PHSRC-9"));
            assertThat(moved.name()).isEqualTo("Nawaloka Hospital");
            assertThat(moved.latitude()).isEqualByComparingTo("6.9185");

            assertThatThrownBy(() -> s.create(1L, new Upsert(1L, "nawaloka hospital", "Colombo", null, "PRIVATE", null,
                    new BigDecimal("6.9"), new BigDecimal("79.8"), null)))
                    .isInstanceOf(ConflictException.class).extracting("code").isEqualTo("HOSPITAL_DUPLICATE");

            s.status(1L, h.hospitalId(), "INACTIVE");
            assertThat(s.search(1L, "Colombo", null, null, null, null, 0, 10).getContent()).extracting("name")
                    .containsExactly("Asiri Central Hospital");
            assertThat(s.adminList(1L, "Colombo", null, "INACTIVE", 0, 10).getTotalElements()).isEqualTo(1);

            // Re-import matches by sourceRef: renamed back, no duplicate row, nothing deleted.
            var again = s.importCsv(1L, 1L, CSV);
            assertThat(again.created()).isZero();
            assertThat(again.updated()).isEqualTo(1);
            assertThat(again.unchanged()).isEqualTo(3);
            assertThat(s.adminList(1L, null, null, null, 0, 50).getTotalElements()).isEqualTo(4);
        });
    }

    @Test void badSearchInputIsRejected() {
        withService(s -> {
            assertThatThrownBy(() -> s.search(1L, null, null, new BigDecimal("6.9"), null, null, 0, 10))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> s.search(1L, null, null, new BigDecimal("6.9"), new BigDecimal("79.8"), 500.0, 0, 10))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> s.search(1L, null, null, null, null, null, 0, 500)).isInstanceOf(IllegalArgumentException.class);
        });
    }

    @Test void migrationV024RunsOnMySqlMode() throws Exception {
        try (var db = DriverManager.getConnection("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL")) {
            ScriptUtils.executeSqlScript(db, new FileSystemResource("src/main/resources/db/migration/V024__hospital.sql"));
            try (var rs = db.createStatement().executeQuery("select count(*) from hospital_directory")) { assertThat(rs.next()).isTrue(); }
        }
    }
}
