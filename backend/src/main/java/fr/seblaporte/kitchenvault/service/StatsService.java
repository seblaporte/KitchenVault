package fr.seblaporte.kitchenvault.service;

import fr.seblaporte.kitchenvault.ai.planner.RecipeProfile;
import fr.seblaporte.kitchenvault.config.AiProperties;
import fr.seblaporte.kitchenvault.entity.SyncStatus;
import fr.seblaporte.kitchenvault.repository.CollectionRepository;
import fr.seblaporte.kitchenvault.repository.MealPlanEntryRepository;
import fr.seblaporte.kitchenvault.repository.RecipeRepository;
import fr.seblaporte.kitchenvault.repository.SyncRunRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

@Service
@Transactional(readOnly = true)
public class StatsService {

    private final RecipeRepository recipeRepository;
    private final CollectionRepository collectionRepository;
    private final SyncRunRepository syncRunRepository;
    private final MealPlanEntryRepository mealPlanEntryRepository;
    private final AiProperties aiProperties;
    private final Clock clock;

    @Autowired
    public StatsService(
            RecipeRepository recipeRepository,
            CollectionRepository collectionRepository,
            SyncRunRepository syncRunRepository,
            MealPlanEntryRepository mealPlanEntryRepository,
            AiProperties aiProperties
    ) {
        this(recipeRepository, collectionRepository, syncRunRepository, mealPlanEntryRepository, aiProperties,
                Clock.systemDefaultZone());
    }

    StatsService(RecipeRepository recipeRepository, CollectionRepository collectionRepository,
                 SyncRunRepository syncRunRepository, MealPlanEntryRepository mealPlanEntryRepository,
                 AiProperties aiProperties, Clock clock) {
        this.recipeRepository = recipeRepository;
        this.collectionRepository = collectionRepository;
        this.syncRunRepository = syncRunRepository;
        this.mealPlanEntryRepository = mealPlanEntryRepository;
        this.aiProperties = aiProperties;
        this.clock = clock;
    }

    /** Fenêtre de mesure de la variété : 8 semaines glissantes. */
    static final int VARIETY_WINDOW_DAYS = 56;

    public record AdminStats(long recipeCount, long collectionCount, Instant lastSuccessfulSyncAt,
                             PlannerVariety plannerVariety) {}

    public record PlannerVariety(int windowDays, long plannedMeals, long distinctRecipes, long mealCatalogSize) {}

    public AdminStats getAdminStats() {
        long recipeCount = recipeRepository.count();
        long collectionCount = collectionRepository.count();
        Instant lastSuccessfulSyncAt = syncRunRepository
                .findTopByStatusOrderByStartedAtDesc(SyncStatus.SUCCESS)
                .map(run -> run.getCompletedAt())
                .orElse(null);

        return new AdminStats(recipeCount, collectionCount, lastSuccessfulSyncAt, plannerVariety());
    }

    private PlannerVariety plannerVariety() {
        LocalDate to = LocalDate.now(clock);
        LocalDate from = to.minusDays(VARIETY_WINDOW_DAYS - 1L);
        List<String> mealCategories = aiProperties.planner().mealCategoryPrefixes();
        long mealCatalogSize = RecipeProfile.assemble(recipeRepository.findRecipeCategoryRows(), List.of())
                .values().stream()
                .filter(profile -> profile.isMeal(mealCategories))
                .count();
        return new PlannerVariety(VARIETY_WINDOW_DAYS,
                mealPlanEntryRepository.countPlannedMeals(from, to),
                mealPlanEntryRepository.countDistinctPlannedRecipes(from, to),
                mealCatalogSize);
    }
}
