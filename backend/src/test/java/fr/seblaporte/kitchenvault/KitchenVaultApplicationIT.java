package fr.seblaporte.kitchenvault;

import fr.seblaporte.kitchenvault.ai.agent.PlannerIntentAgent;
import fr.seblaporte.kitchenvault.ai.agent.WeeklyMealPlanAgent;
import fr.seblaporte.kitchenvault.ai.planner.RecipeCandidateSelector;
import fr.seblaporte.kitchenvault.config.AiProperties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Démarre le contexte complet sur une base Testcontainers : câblage des agents et du sélecteur,
 * binding de la configuration {@code ai.planner}, migrations Liquibase et validation du schéma
 * par Hibernate ({@code ddl-auto: validate}). Aucun appel n'est fait au LLM.
 */
@SpringBootTest(properties = {
        "ai.ovh.api-key=test-key",
        "ai.ovh-embedding.api-key=test-key"
})
@ActiveProfiles("test")
class KitchenVaultApplicationIT {

    @Autowired AiProperties aiProperties;
    @Autowired RecipeCandidateSelector candidateSelector;
    @Autowired WeeklyMealPlanAgent weeklyMealPlanAgent;
    @Autowired PlannerIntentAgent plannerIntentAgent;

    @Test
    void contextLoads_withPlannerConfiguration() {
        AiProperties.PlannerProperties planner = aiProperties.planner();
        assertThat(planner.rotationDays()).isEqualTo(28);
        assertThat(planner.candidateCount()).isEqualTo(40);
        assertThat(planner.mealCategoryPrefixes()).contains("Plat principal", "Soupes");
        assertThat(planner.intentExtractionEnabled()).isTrue();
        assertThat(candidateSelector).isNotNull();
        assertThat(weeklyMealPlanAgent).isNotNull();
        assertThat(plannerIntentAgent).isNotNull();
    }
}
