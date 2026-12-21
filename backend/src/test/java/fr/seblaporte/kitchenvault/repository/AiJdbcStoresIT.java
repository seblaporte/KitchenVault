package fr.seblaporte.kitchenvault.repository;

import fr.seblaporte.kitchenvault.ai.service.EmbeddingIndexRunStore;
import fr.seblaporte.kitchenvault.entity.ShoppingCategory;
import fr.seblaporte.kitchenvault.generated.model.AiErrorCode;
import fr.seblaporte.kitchenvault.service.shopping.IngredientCategoryCache;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.junit.jupiter.Testcontainers;

import javax.sql.DataSource;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Stockages JDBC de l'IA sur PostgreSQL réel (tables créées par Liquibase). */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@Testcontainers
@Import({EmbeddingIndexRunStore.class, IngredientCategoryCache.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class AiJdbcStoresIT {

    @Autowired EmbeddingIndexRunStore runStore;
    @Autowired IngredientCategoryCache categoryCache;
    @Autowired DataSource dataSource;

    @BeforeEach
    void cleanUp() {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        jdbc.update("DELETE FROM embedding_index_run");
        jdbc.update("DELETE FROM ingredient_category");
    }

    @Test
    void embeddingIndexRuns_latestReflectsTheLastRunAndItsOutcome() {
        assertThat(runStore.latest()).isEmpty();

        long first = runStore.start();
        runStore.succeed(first, 415);
        long second = runStore.start();
        assertThat(runStore.latest()).get().extracting(EmbeddingIndexRunStore.Run::status)
                .isEqualTo(EmbeddingIndexRunStore.Status.RUNNING);

        runStore.fail(second, AiErrorCode.AI_AUTHENTICATION_FAILED, "x".repeat(5000));

        EmbeddingIndexRunStore.Run latest = runStore.latest().orElseThrow();
        assertThat(latest.status()).isEqualTo(EmbeddingIndexRunStore.Status.FAILED);
        assertThat(latest.errorCode()).isEqualTo(AiErrorCode.AI_AUTHENTICATION_FAILED);
        assertThat(latest.errorMessage()).hasSize(1000);
        assertThat(latest.completedAt()).isNotNull();
        assertThat(latest.indexedRecipes()).isNull();
        assertThat(runStore.countIndexedRecipes()).isZero();
    }

    @Test
    void ingredientCategoryCache_returnsKnownKeys_andKeepsTheFirstCategory() {
        assertThat(categoryCache.findAll(List.of())).isEmpty();

        categoryCache.saveAll(Map.of("carotte", ShoppingCategory.PRODUCE, "creme", ShoppingCategory.DAIRY));
        categoryCache.saveAll(Map.of("carotte", ShoppingCategory.OTHER));

        assertThat(categoryCache.findAll(List.of("carotte", "creme", "inconnu")))
                .containsExactlyInAnyOrderEntriesOf(Map.of(
                        "carotte", ShoppingCategory.PRODUCE,
                        "creme", ShoppingCategory.DAIRY));
    }
}
