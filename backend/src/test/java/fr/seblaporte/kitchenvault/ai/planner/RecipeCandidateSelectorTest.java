package fr.seblaporte.kitchenvault.ai.planner;

import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.output.Response;
import dev.langchain4j.store.embedding.EmbeddingMatch;
import dev.langchain4j.store.embedding.EmbeddingSearchRequest;
import dev.langchain4j.store.embedding.EmbeddingSearchResult;
import dev.langchain4j.store.embedding.EmbeddingStore;
import fr.seblaporte.kitchenvault.config.AiProperties.PlannerProperties;
import fr.seblaporte.kitchenvault.entity.Recipe;
import fr.seblaporte.kitchenvault.entity.RecipeListRole;
import fr.seblaporte.kitchenvault.entity.SeasonalVegetable;
import fr.seblaporte.kitchenvault.repository.RecipeCategoryRow;
import fr.seblaporte.kitchenvault.repository.RecipeIngredientRow;
import fr.seblaporte.kitchenvault.repository.RecipeRepository;
import fr.seblaporte.kitchenvault.repository.SeasonalVegetableRepository;
import fr.seblaporte.kitchenvault.service.MealPlanService;
import fr.seblaporte.kitchenvault.service.RecipeListService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class RecipeCandidateSelectorTest {

    private static final LocalDate WEEK_START = LocalDate.of(2026, 12, 21);
    private static final List<String> MEAL_CATEGORIES = List.of("Plat principal", "Soupes");
    private static final PlannerProperties PROPERTIES = properties(28, 3.0, 0.0, 0.0);

    @Mock RecipeRepository recipeRepository;
    @Mock RecipeListService recipeListService;
    @Mock MealPlanService mealPlanService;
    @Mock SeasonalVegetableRepository seasonalVegetableRepository;
    @Mock EmbeddingStore<TextSegment> embeddingStore;
    @Mock EmbeddingModel embeddingModel;

    private RecipeCandidateSelector selector;

    @BeforeEach
    void setUp() {
        selector = newSelector(PROPERTIES, new Random(42));
        catalog(10);
        when(recipeListService.getRejectedRecipeIds()).thenReturn(Set.of());
        when(recipeListService.getFavoriteRecipeIds()).thenReturn(Set.of());
        when(recipeListService.getDiscoveryRecipeIds()).thenReturn(Set.of());
        when(mealPlanService.getPlannedRecipeIds(any(), any())).thenReturn(Set.of());
        when(seasonalVegetableRepository.findByMonth(anyInt())).thenReturn(List.of());
        when(recipeRepository.findRecipeIngredientRows()).thenAnswer(invocation -> ingredientRows);
        when(recipeRepository.findAllById(any())).thenAnswer(invocation -> {
            Iterable<String> ids = invocation.getArgument(0);
            List<Recipe> recipes = new java.util.ArrayList<>();
            ids.forEach(id -> recipes.add(recipe(id)));
            return recipes;
        });
    }

    @Test
    void select_neverProposesRejectedOrExcludedRecipes() {
        when(recipeListService.getRejectedRecipeIds()).thenReturn(Set.of("r0", "r1"));

        List<RecipeCandidate> result = selector.select(request(Set.of("r2"), Set.of(), null, 10));

        assertThat(ids(result)).doesNotContain("r0", "r1", "r2").hasSize(7);
    }

    @Test
    void select_excludesRecentlyPlannedRecipes_includingFavorites_whenCatalogIsSufficient() {
        when(mealPlanService.getPlannedRecipeIds(any(), any())).thenReturn(Set.of("r0", "r1"));
        when(recipeListService.getFavoriteRecipeIds()).thenReturn(Set.of("r0"));

        List<RecipeCandidate> result = selector.select(request(Set.of(), Set.of(), null, 8));

        assertThat(ids(result)).hasSize(8).doesNotContain("r0", "r1");
        assertThat(result).noneMatch(RecipeCandidate::recentlyPlanned);
    }

    @Test
    void select_topsUpWithRecentlyPlannedRecipes_whenFreshCatalogIsTooSmall() {
        when(mealPlanService.getPlannedRecipeIds(any(), any())).thenReturn(Set.of("r0", "r1", "r2"));

        List<RecipeCandidate> result = selector.select(request(Set.of(), Set.of(), null, 9));

        assertThat(result).hasSize(9);
        // The 7 fresh recipes come first, then 2 of the recently planned ones, flagged as such.
        assertThat(ids(result.subList(0, 7))).doesNotContain("r0", "r1", "r2");
        assertThat(result.subList(7, 9)).allMatch(RecipeCandidate::recentlyPlanned);
    }

    @Test
    void select_reusesAlreadyProposedRecipesOnlyAsLastResort() {
        when(mealPlanService.getPlannedRecipeIds(any(), any())).thenReturn(Set.of("r3"));
        Set<String> proposed = Set.of("r0", "r1", "r2");

        List<RecipeCandidate> notNeeded = selector.select(request(Set.of(), proposed, null, 6));
        assertThat(ids(notNeeded)).hasSize(6).doesNotContain("r0", "r1", "r2", "r3");

        List<RecipeCandidate> lastResort = selector.select(request(Set.of(), proposed, null, 10));
        assertThat(lastResort).hasSize(10);
        // Order of tiers: fresh (6), then recent (r3), then already proposed (r0..r2).
        assertThat(lastResort.get(6).id()).isEqualTo("r3");
        assertThat(ids(lastResort.subList(7, 10))).containsExactlyInAnyOrder("r0", "r1", "r2");
    }

    @Test
    void select_rotationWindowCoversWeeksBeforeAndAfterThePlannedWeek() {
        selector.select(request(Set.of(), Set.of(), null, 5));

        verify(mealPlanService).getPlannedRecipeIds(WEEK_START.minusDays(28), WEEK_START.plusDays(6 + 28));
    }

    @Test
    void select_rotationDisabled_doesNotQueryHistory() {
        selector = newSelector(properties(0, 3.0, 0.0, 0.0), new Random(1));

        selector.select(request(Set.of(), Set.of(), null, 5));

        verify(mealPlanService, never()).getPlannedRecipeIds(any(), any());
    }

    @Test
    void select_returnsDistinctRecipes_andNeverMoreThanRequested() {
        catalog(100);

        List<RecipeCandidate> result = selector.select(request(Set.of(), Set.of(), null, 40));

        assertThat(ids(result)).hasSize(40).doesNotHaveDuplicates();
    }

    @Test
    void select_drawsDifferentRecipesFromOneCallToTheNext() {
        catalog(100);

        Set<String> first = Set.copyOf(ids(selector.select(request(Set.of(), Set.of(), null, 10))));
        Set<String> second = Set.copyOf(ids(selector.select(request(Set.of(), Set.of(), null, 10))));

        assertThat(first).isNotEqualTo(second);
    }

    @Test
    void select_drawsFavoritesMoreOftenThanOtherRecipes_withoutMonopolizingTheSelection() {
        catalog(100);
        Set<String> favorites = IntStream.range(0, 10).mapToObj(i -> "r" + i).collect(Collectors.toSet());
        when(recipeListService.getFavoriteRecipeIds()).thenReturn(favorites);

        Map<String, Integer> hits = new HashMap<>();
        int runs = 500;
        for (int i = 0; i < runs; i++) {
            ids(selector.select(request(Set.of(), Set.of(), null, 10)))
                    .forEach(id -> hits.merge(id, 1, Integer::sum));
        }

        double favoriteRate = favorites.stream().mapToInt(id -> hits.getOrDefault(id, 0)).sum() / (10.0 * runs);
        double otherRate = hits.entrySet().stream().filter(e -> !favorites.contains(e.getKey()))
                .mapToInt(Map.Entry::getValue).sum() / (90.0 * runs);
        assertThat(favoriteRate).isGreaterThan(otherRate * 1.5);
        // ... but every non-favorite recipe still gets its turn over time.
        assertThat(hits.keySet()).hasSize(100);
    }

    @Test
    void select_tagsRoles() {
        when(recipeListService.getFavoriteRecipeIds()).thenReturn(Set.of("r0"));
        when(recipeListService.getDiscoveryRecipeIds()).thenReturn(Set.of("r1"));

        List<RecipeCandidate> result = selector.select(request(Set.of(), Set.of(), null, 10));

        assertThat(result).filteredOn(c -> c.id().equals("r0")).singleElement()
                .extracting(RecipeCandidate::role).isEqualTo(RecipeListRole.FAVORITES);
        assertThat(result).filteredOn(c -> c.id().equals("r1")).singleElement()
                .extracting(RecipeCandidate::role).isEqualTo(RecipeListRole.DISCOVERY);
        assertThat(result).filteredOn(c -> c.id().equals("r2")).singleElement()
                .extracting(RecipeCandidate::role).isNull();
    }

    @Test
    void select_withoutSemanticQuery_doesNotCallEmbeddingModel() {
        selector.select(request(Set.of(), Set.of(), "  ", 5));

        verify(embeddingModel, never()).embed(anyString());
        verify(embeddingStore, never()).search(any());
    }

    @Test
    void select_semanticMatchesAreBoostedAndTagged() {
        catalog(100);
        stubSemanticMatches("r50", "r51", "r52");
        selector = newSelector(properties(28, 200.0, 0.0, 0.0), new Random(7));

        List<RecipeCandidate> result = selector.select(request(Set.of(), Set.of(), "poisson", 5));

        assertThat(ids(result)).contains("r50", "r51", "r52");
        assertThat(result).filteredOn(RecipeCandidate::semanticMatch)
                .extracting(RecipeCandidate::id).containsExactlyInAnyOrder("r50", "r51", "r52");
    }

    @Test
    void select_semanticSearchFiltersOutRejectedAndExcludedRecipes() {
        when(recipeListService.getRejectedRecipeIds()).thenReturn(Set.of("r0"));
        stubSemanticMatches("r3");

        selector.select(request(Set.of("r1"), Set.of(), "poisson", 5));

        ArgumentCaptor<EmbeddingSearchRequest> captor = ArgumentCaptor.forClass(EmbeddingSearchRequest.class);
        verify(embeddingStore).search(captor.capture());
        assertThat(captor.getValue().filter()).isNotNull();
        assertThat(captor.getValue().filter().toString()).contains("r0", "r1");
        assertThat(captor.getValue().maxResults()).isEqualTo(30);
    }

    @Test
    void select_semanticSearchFailure_fallsBackToPlainDraw() {
        when(embeddingModel.embed(anyString())).thenThrow(new RuntimeException("embedding endpoint down"));

        List<RecipeCandidate> result = selector.select(request(Set.of(), Set.of(), "poisson", 5));

        assertThat(result).hasSize(5).noneMatch(RecipeCandidate::semanticMatch);
    }

    @Test
    void select_neverProposesNonMealRecipes_butKeepsMixedOnes() {
        catalogRows(List.of(
                new RecipeCategoryRow("main", "Poulet rôti", 60, "Plat principal - Viandes"),
                new RecipeCategoryRow("cake", "Tarte aux pommes", 60, "Pâtisserie, gâteaux et tartes"),
                new RecipeCategoryRow("dip", "Houmous", 10, "Apéritifs, mises en bouche et snacks"),
                new RecipeCategoryRow("soup", "Soupe chinoise", 30, "Apéritifs, mises en bouche et snacks"),
                new RecipeCategoryRow("soup", "Soupe chinoise", 30, "Soupes"),
                new RecipeCategoryRow("nocat", "Recette sans catégorie", 30, null)));

        List<RecipeCandidate> result = selector.select(request(Set.of(), Set.of(), null, 10));

        assertThat(ids(result)).containsExactlyInAnyOrder("main", "soup", "nocat");
    }

    @Test
    void select_excludesRecipesMentioningRefusedIngredients_inNameCategoryOrIngredients() {
        catalogRows(List.of(
                new RecipeCategoryRow("pork", "Filet mignon au miel", 40, "Plat principal - Viandes"),
                new RecipeCategoryRow("named", "Rôti de porc", 60, "Plat principal - Viandes"),
                new RecipeCategoryRow("fish", "Dos de cabillaud", 30, "Plat principal - Poissons et fruits de mer"),
                new RecipeCategoryRow("veggie", "Curry de lentilles", 35, "Plat principal - Végétarien")));
        ingredientRows = List.of(
                new RecipeIngredientRow("pork", "de filet mignon de porc"),
                new RecipeIngredientRow("veggie", "de lentilles corail"));

        List<RecipeCandidate> result = selector.select(new CandidateRequest(
                WEEK_START, Set.of(), Set.of(), null, List.of("porc", "poisson"), null, 10));

        assertThat(ids(result)).containsExactly("veggie");
    }

    @Test
    void select_respectsMaxTotalTime_keepingRecipesWithUnknownTime() {
        catalogRows(List.of(
                new RecipeCategoryRow("quick", "Wok", 20, "Plat principal - Viandes"),
                new RecipeCategoryRow("slow", "Pot-au-feu", 180, "Plat principal - Viandes"),
                new RecipeCategoryRow("unknown", "Mystère", null, "Plat principal - Viandes")));

        List<RecipeCandidate> result = selector.select(new CandidateRequest(
                WEEK_START, Set.of(), Set.of(), null, List.of(), 30, 10));

        assertThat(ids(result)).containsExactlyInAnyOrder("quick", "unknown");
    }

    @Test
    void select_tagsAndBoostsSeasonalRecipes_ignoringProcessedFormsAndYearRoundVegetables() {
        catalog(4);
        ingredientRows = List.of(
                new RecipeIngredientRow("r0", "de poireaux"),
                new RecipeIngredientRow("r1", "de concentré de tomate"),
                new RecipeIngredientRow("r2", "de carottes"),
                new RecipeIngredientRow("r3", "de pousses d'épinards"));
        when(seasonalVegetableRepository.findByMonth(12)).thenReturn(List.of(
                new SeasonalVegetable("Poireau", new int[]{10, 11, 12, 1, 2, 3}),
                new SeasonalVegetable("Tomate", new int[]{12}),
                new SeasonalVegetable("Carotte", new int[]{1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12})));

        List<RecipeCandidate> result = selector.select(request(Set.of(), Set.of(), null, 4));

        assertThat(result).filteredOn(c -> c.id().equals("r0")).singleElement()
                .extracting(RecipeCandidate::seasonalIngredients).isEqualTo(List.of("Poireau"));
        assertThat(result).filteredOn(c -> !c.id().equals("r0")).allMatch(c -> c.seasonalIngredients().isEmpty());
    }

    @Test
    void select_seasonUsesTheMonthOfTheMiddleOfTheWeek() {
        // Week of Monday 2026-06-29: Thursday is 2026-07-02, so July vegetables apply.
        selector.select(new CandidateRequest(LocalDate.of(2026, 6, 29), Set.of(), Set.of(), null, 5));

        verify(seasonalVegetableRepository).findByMonth(7);
    }

    @Test
    void select_reservesAShareOfCandidatesForDiscoveryRecipes() {
        catalog(200);
        Set<String> discoveries = Set.of("r0", "r1", "r2", "r3", "r4", "r5");
        when(recipeListService.getDiscoveryRecipeIds()).thenReturn(discoveries);
        selector = newSelector(properties(28, 3.0, 0.0, 0.15), new Random(3));

        for (int i = 0; i < 20; i++) {
            List<RecipeCandidate> result = selector.select(request(Set.of(), Set.of(), null, 40));
            // 15 % of 40 = 6 slots, and there are exactly 6 discovery recipes: all of them, every time.
            assertThat(ids(result)).containsAll(discoveries).hasSize(40).doesNotHaveDuplicates();
        }
    }

    @Test
    void select_favoriteQuotaIsCappedByAvailableFavorites() {
        catalog(50);
        when(recipeListService.getFavoriteRecipeIds()).thenReturn(Set.of("r0", "r1"));
        selector = newSelector(properties(28, 3.0, 0.5, 0.0), new Random(5));

        List<RecipeCandidate> result = selector.select(request(Set.of(), Set.of(), null, 20));

        assertThat(ids(result)).contains("r0", "r1").hasSize(20).doesNotHaveDuplicates();
    }

    @Test
    void select_zeroCount_returnsEmpty() {
        assertThat(selector.select(request(Set.of(), Set.of(), null, 0))).isEmpty();
    }

    // ── helpers ─────────────────────────────────────────────────────────────────────────────

    private List<RecipeIngredientRow> ingredientRows = List.of();

    private static PlannerProperties properties(int rotationDays, double semanticWeight,
                                                double favoriteQuota, double discoveryQuota) {
        return new PlannerProperties(rotationDays, 40, 20, 2.0, 1.5, semanticWeight, 30,
                1.5, favoriteQuota, discoveryQuota, MEAL_CATEGORIES, true);
    }

    private RecipeCandidateSelector newSelector(PlannerProperties properties, Random random) {
        return new RecipeCandidateSelector(recipeRepository, recipeListService, mealPlanService,
                seasonalVegetableRepository, embeddingStore, embeddingModel, properties, random);
    }

    /** Catalogue de {@code size} plats principaux r0..r{size-1}, de 30 minutes chacun. */
    private void catalog(int size) {
        catalogRows(IntStream.range(0, size)
                .mapToObj(i -> new RecipeCategoryRow("r" + i, "Recette r" + i, 30, "Plat principal - Viandes"))
                .toList());
    }

    private void catalogRows(List<RecipeCategoryRow> rows) {
        when(recipeRepository.findRecipeCategoryRows()).thenReturn(rows);
    }

    private void stubSemanticMatches(String... ids) {
        when(embeddingModel.embed(anyString())).thenReturn(Response.from(Embedding.from(new float[]{1f, 0f})));
        List<EmbeddingMatch<TextSegment>> matches = new java.util.ArrayList<>();
        for (int i = 0; i < ids.length; i++) {
            TextSegment segment = TextSegment.from("recette " + ids[i], Metadata.from("recipeId", ids[i]));
            matches.add(new EmbeddingMatch<>(0.9 - i * 0.01, "emb-" + ids[i], null, segment));
        }
        when(embeddingStore.search(any())).thenReturn(new EmbeddingSearchResult<>(matches));
    }

    private static CandidateRequest request(Set<String> excluded, Set<String> proposed, String query, int count) {
        return new CandidateRequest(WEEK_START, new HashSet<>(excluded), new HashSet<>(proposed), query, count);
    }

    private static Recipe recipe(String id) {
        Recipe recipe = new Recipe(id);
        recipe.setName("Recette " + id);
        return recipe;
    }

    private static List<String> ids(List<RecipeCandidate> candidates) {
        return candidates.stream().map(RecipeCandidate::id).toList();
    }
}
