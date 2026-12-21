package fr.seblaporte.kitchenvault.service;

import fr.seblaporte.kitchenvault.config.AiProperties;
import fr.seblaporte.kitchenvault.repository.MealPlanEntryRepository;
import fr.seblaporte.kitchenvault.repository.RecipeCategoryRow;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;

import fr.seblaporte.kitchenvault.entity.SyncRun;
import fr.seblaporte.kitchenvault.entity.SyncStatus;
import fr.seblaporte.kitchenvault.repository.CollectionRepository;
import fr.seblaporte.kitchenvault.repository.RecipeRepository;
import fr.seblaporte.kitchenvault.repository.SyncRunRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.Optional;

import fr.seblaporte.kitchenvault.ai.service.EmbeddingIndexRunStore;
import fr.seblaporte.kitchenvault.generated.model.AiErrorCode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class StatsServiceTest {

    @Mock RecipeRepository recipeRepository;
    @Mock CollectionRepository collectionRepository;
    @Mock SyncRunRepository syncRunRepository;
    @Mock MealPlanEntryRepository mealPlanEntryRepository;
    @Mock EmbeddingIndexRunStore embeddingIndexRunStore;

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 21);
    private StatsService statsService;

    @BeforeEach
    void setUp() {
        AiProperties.PlannerProperties planner = new AiProperties.PlannerProperties(28, 40, 20, 2.0, 1.5, 3.0, 30,
                1.5, 0.2, 0.15, List.of("Plat principal", "Soupes"), true);
        statsService = new StatsService(recipeRepository, collectionRepository, syncRunRepository,
                mealPlanEntryRepository, new AiProperties(null, null, null, planner), embeddingIndexRunStore,
                Clock.fixed(TODAY.atStartOfDay(ZoneOffset.UTC).toInstant(), ZoneOffset.UTC));
    }

    @Test
    void getAdminStats_plannerVariety_countsLastEightWeeksAgainstTheMealCatalog() {
        when(syncRunRepository.findTopByStatusOrderByStartedAtDesc(SyncStatus.SUCCESS)).thenReturn(Optional.empty());
        when(recipeRepository.findRecipeCategoryRows()).thenReturn(List.of(
                new RecipeCategoryRow("r1", "Poulet", 60, "Plat principal - Viandes"),
                new RecipeCategoryRow("r2", "Soupe", 30, "Soupes"),
                new RecipeCategoryRow("r2", "Soupe", 30, "Plat principal - Autre"),
                new RecipeCategoryRow("r3", "Tarte", 60, "Pâtisserie, gâteaux et tartes")));
        LocalDate from = LocalDate.of(2026, 10, 27);
        when(mealPlanEntryRepository.countPlannedMeals(from, TODAY)).thenReturn(80L);
        when(mealPlanEntryRepository.countDistinctPlannedRecipes(from, TODAY)).thenReturn(52L);

        StatsService.PlannerVariety variety = statsService.getAdminStats().plannerVariety();

        assertThat(variety).isEqualTo(new StatsService.PlannerVariety(56, 80, 52, 2));
    }

    @Test
    void getAdminStats_returnsCorrectCounts() {
        when(recipeRepository.count()).thenReturn(42L);
        when(collectionRepository.count()).thenReturn(5L);
        when(syncRunRepository.findTopByStatusOrderByStartedAtDesc(SyncStatus.SUCCESS))
                .thenReturn(Optional.empty());

        StatsService.AdminStats stats = statsService.getAdminStats();

        assertThat(stats.recipeCount()).isEqualTo(42L);
        assertThat(stats.collectionCount()).isEqualTo(5L);
        assertThat(stats.lastSuccessfulSyncAt()).isNull();
    }

    @Test
    void getAdminStats_withLastSuccessfulSync_returnsCompletedAt() {
        SyncRun run = SyncRun.start();
        run.complete(3, 10);
        Instant expectedTime = run.getCompletedAt();

        when(recipeRepository.count()).thenReturn(10L);
        when(collectionRepository.count()).thenReturn(3L);
        when(syncRunRepository.findTopByStatusOrderByStartedAtDesc(SyncStatus.SUCCESS))
                .thenReturn(Optional.of(run));

        StatsService.AdminStats stats = statsService.getAdminStats();

        assertThat(stats.lastSuccessfulSyncAt()).isEqualTo(expectedTime);
    }

    @Test
    void getAdminStats_embeddingIndex_reportsIndexSizeAndLastFailedRun() {
        when(syncRunRepository.findTopByStatusOrderByStartedAtDesc(SyncStatus.SUCCESS)).thenReturn(Optional.empty());
        when(recipeRepository.count()).thenReturn(415L);
        EmbeddingIndexRunStore.Run failed = new EmbeddingIndexRunStore.Run(Instant.parse("2026-12-21T08:00:00Z"),
                Instant.parse("2026-12-21T08:00:02Z"), EmbeddingIndexRunStore.Status.FAILED, null,
                AiErrorCode.AI_AUTHENTICATION_FAILED, "Forbidden: authentication failed.");
        when(embeddingIndexRunStore.countIndexedRecipes()).thenReturn(0L);
        when(embeddingIndexRunStore.latest()).thenReturn(Optional.of(failed));

        StatsService.EmbeddingIndexStatus index = statsService.getAdminStats().embeddingIndex();

        assertThat(index.indexedRecipes()).isZero();
        assertThat(index.recipeCount()).isEqualTo(415L);
        assertThat(index.lastRun()).isEqualTo(failed);
    }
}
