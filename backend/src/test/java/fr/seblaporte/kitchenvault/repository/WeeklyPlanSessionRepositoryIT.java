package fr.seblaporte.kitchenvault.repository;

import fr.seblaporte.kitchenvault.entity.WeeklyPlanSession;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Vérifie le mapping des colonnes jsonb de la mémoire de session du planificateur : sans
 * {@code @JdbcTypeCode(SqlTypes.JSON)}, Hibernate lie la chaîne en varchar et PostgreSQL
 * rejette l'insertion.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@Testcontainers
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class WeeklyPlanSessionRepositoryIT {

    @Autowired WeeklyPlanSessionRepository sessionRepository;

    @BeforeEach
    void cleanUp() {
        sessionRepository.deleteAll();
    }

    @Test
    void save_persistsProposedRecipeIdsAndConstraintsAsJsonb() {
        WeeklyPlanSession session = new WeeklyPlanSession("s-1", LocalDate.of(2026, 12, 21));
        session.setProposedRecipeIds("[\"r1\",\"r2\"]");
        session.setConstraints("{\"absenceDays\":[\"MONDAY\"],\"priorityIngredients\":\"saumon\","
                + "\"thermalConstraintDays\":[],\"freeText\":null}");

        sessionRepository.save(session);

        WeeklyPlanSession reloaded = sessionRepository.findById("s-1").orElseThrow();
        assertThat(reloaded.getProposedRecipeIds()).contains("r1").contains("r2");
        assertThat(reloaded.getConstraints()).contains("saumon").contains("MONDAY");
    }

    @Test
    void save_acceptsNullMemoryColumns() {
        sessionRepository.save(new WeeklyPlanSession("s-2", LocalDate.of(2026, 12, 21)));

        WeeklyPlanSession reloaded = sessionRepository.findById("s-2").orElseThrow();
        assertThat(reloaded.getProposedRecipeIds()).isNull();
        assertThat(reloaded.getConstraints()).isNull();
    }
}
