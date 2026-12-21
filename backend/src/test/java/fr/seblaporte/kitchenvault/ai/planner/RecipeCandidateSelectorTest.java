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
import fr.seblaporte.kitchenvault.repository.RecipeRepository;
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
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class RecipeCandidateSelectorTest {

    private static final LocalDate WEEK_START = LocalDate.of(2026, 12, 21);
    private static final PlannerProperties PROPERTIES =
            new PlannerProperties(28, 40, 20, 2.0, 1.5, 3.0, 30);

    @Mock RecipeRepository recipeRepository;
    @Mock RecipeListService recipeListService;
    @Mock MealPlanService mealPlanService;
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
        selector = newSelector(new PlannerProperties(0, 40, 20, 2.0, 1.5, 3.0, 30), new Random(1));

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
        selector = newSelector(new PlannerProperties(28, 40, 20, 2.0, 1.5, 200.0, 30), new Random(7));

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
    void select_zeroCount_returnsEmpty() {
        assertThat(selector.select(request(Set.of(), Set.of(), null, 0))).isEmpty();
    }

    // ── helpers ─────────────────────────────────────────────────────────────────────────────

    private RecipeCandidateSelector newSelector(PlannerProperties properties, Random random) {
        return new RecipeCandidateSelector(recipeRepository, recipeListService, mealPlanService,
                embeddingStore, embeddingModel, properties, random);
    }

    private void catalog(int size) {
        when(recipeRepository.findAllIds())
                .thenReturn(IntStream.range(0, size).mapToObj(i -> "r" + i).toList());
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
