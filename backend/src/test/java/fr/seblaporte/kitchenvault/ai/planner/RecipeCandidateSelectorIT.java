package fr.seblaporte.kitchenvault.ai.planner;

import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.output.Response;
import dev.langchain4j.store.embedding.EmbeddingStore;
import dev.langchain4j.store.embedding.pgvector.PgVectorEmbeddingStore;
import fr.seblaporte.kitchenvault.config.AiProperties.PlannerProperties;
import fr.seblaporte.kitchenvault.entity.Category;
import fr.seblaporte.kitchenvault.entity.Ingredient;
import fr.seblaporte.kitchenvault.entity.IngredientGroup;
import fr.seblaporte.kitchenvault.entity.MealPlanEntry;
import fr.seblaporte.kitchenvault.entity.MealType;
import fr.seblaporte.kitchenvault.entity.Recipe;
import fr.seblaporte.kitchenvault.repository.CategoryRepository;
import fr.seblaporte.kitchenvault.repository.MealPlanEntryRepository;
import fr.seblaporte.kitchenvault.repository.RecipeRepository;
import fr.seblaporte.kitchenvault.repository.SeasonalVegetableRepository;
import fr.seblaporte.kitchenvault.service.MealPlanService;
import fr.seblaporte.kitchenvault.service.RecipeListService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.junit.jupiter.Testcontainers;

import javax.sql.DataSource;
import java.time.LocalDate;
import java.util.List;
import java.util.Random;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Sélection des candidates de bout en bout sur une vraie base : projections JPA, rotation via
 * l'historique de planning, légumes de saison semés par Liquibase et recherche pgvector.
 * Seul le modèle d'embedding est simulé (vecteurs par mots-clés, déterministes).
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@Testcontainers
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class RecipeCandidateSelectorIT {

    /** Lundi 14 décembre 2026 : poireaux de saison (octobre → mars), tomates hors saison. */
    private static final LocalDate WEEK_START = LocalDate.of(2026, 12, 14);
    private static final List<String> KEYWORDS = List.of("saumon", "cabillaud", "poisson", "poulet", "boeuf",
            "poireau", "lentille", "pomme");

    @Autowired RecipeRepository recipeRepository;
    @Autowired CategoryRepository categoryRepository;
    @Autowired MealPlanEntryRepository mealPlanEntryRepository;
    @Autowired SeasonalVegetableRepository seasonalVegetableRepository;
    @Autowired DataSource dataSource;

    private final RecipeListService recipeListService = mock(RecipeListService.class);
    private final EmbeddingModel embeddingModel = new KeywordEmbeddingModel();
    private EmbeddingStore<TextSegment> embeddingStore;
    private RecipeCandidateSelector selector;

    @BeforeEach
    void setUp() {
        embeddingStore = PgVectorEmbeddingStore.datasourceBuilder()
                .datasource(dataSource)
                .table("recipe_embedding_store")
                .dimension(1024)
                .createTable(false)
                .build();
        embeddingStore.removeAll();
        mealPlanEntryRepository.deleteAllInBatch();
        recipeRepository.deleteAll();
        categoryRepository.deleteAll();

        Category meat = categoryRepository.save(new Category("c-meat", "Plat principal - Viandes"));
        Category fish = categoryRepository.save(new Category("c-fish", "Plat principal - Poissons et fruits de mer"));
        Category veggie = categoryRepository.save(new Category("c-veg", "Plat principal - Végétarien"));
        Category pastry = categoryRepository.save(new Category("c-pastry", "Pâtisserie, gâteaux et tartes"));

        save("salmon", "Saumon grillé au citron", 25, fish, "de pavés de saumon", "de citron");
        save("cod", "Cabillaud vapeur", 30, fish, "de dos de cabillaud", "de courgettes");
        save("chicken", "Poulet rôti", 90, meat, "de poulet fermier", "de pommes de terre");
        save("beef", "Bœuf bourguignon", 180, meat, "de bœuf à braiser", "de vin rouge");
        save("leeks", "Gratin de poireaux", 45, veggie, "de poireaux", "de crème");
        save("lentils", "Curry de lentilles", 35, veggie, "de lentilles corail", "de concentré de tomate");
        save("pie", "Tarte aux pommes", 60, pastry, "de pommes", "de pâte brisée");

        // Chicken was cooked ten days before the planned week: inside the 28-day rotation window.
        MealPlanEntry past = new MealPlanEntry();
        past.setEntryDate(WEEK_START.minusDays(10));
        past.setMealType(MealType.DINNER);
        past.setRecipe(recipeRepository.findById("chicken").orElseThrow());
        past.setRecipeNameSnapshot("Poulet rôti");
        past.setRecipeIdSnapshot("chicken");
        mealPlanEntryRepository.save(past);

        when(recipeListService.getRejectedRecipeIds()).thenReturn(Set.of());
        when(recipeListService.getFavoriteRecipeIds()).thenReturn(Set.of());
        when(recipeListService.getDiscoveryRecipeIds()).thenReturn(Set.of());

        PlannerProperties properties = new PlannerProperties(28, 40, 20, 2.0, 1.5, 50.0, 3, 1.5, 0.0, 0.0,
                List.of("Plat principal", "Soupes"), true);
        selector = new RecipeCandidateSelector(recipeRepository, recipeListService,
                new MealPlanService(mealPlanEntryRepository, recipeRepository), seasonalVegetableRepository,
                embeddingStore, embeddingModel, properties, new Random(11));
    }

    @Test
    void select_neverProposesDesserts_andKeepsRecentlyCookedRecipesForLast() {
        List<RecipeCandidate> result = selector.select(new CandidateRequest(WEEK_START, Set.of(), Set.of(), null, 10));

        assertThat(ids(result)).containsExactlyInAnyOrder("salmon", "cod", "chicken", "beef", "leeks", "lentils");
        assertThat(result.get(result.size() - 1).id()).isEqualTo("chicken");
        assertThat(result.get(result.size() - 1).recentlyPlanned()).isTrue();
    }

    @Test
    void select_skipsRecentlyCookedRecipes_whenEnoughFreshOnes() {
        List<RecipeCandidate> result = selector.select(new CandidateRequest(WEEK_START, Set.of(), Set.of(), null, 5));

        assertThat(ids(result)).containsExactlyInAnyOrder("salmon", "cod", "beef", "leeks", "lentils");
    }

    @Test
    void select_tagsRecipesWithFreshSeasonalVegetables() {
        List<RecipeCandidate> result = selector.select(new CandidateRequest(WEEK_START, Set.of(), Set.of(), null, 10));

        assertThat(result).filteredOn(c -> c.id().equals("leeks")).singleElement()
                .extracting(RecipeCandidate::seasonalIngredients).isEqualTo(List.of("Poireau"));
        // Courgettes are out of season in December, canned tomato paste never counts.
        assertThat(result).filteredOn(c -> !c.id().equals("leeks")).allMatch(c -> c.seasonalIngredients().isEmpty());
    }

    @Test
    void select_excludesRefusedIngredients_andTooLongRecipes() {
        List<RecipeCandidate> result = selector.select(new CandidateRequest(
                WEEK_START, Set.of(), Set.of(), null, List.of("boeuf", "poisson"), 60, 10));

        assertThat(ids(result)).containsExactlyInAnyOrder("leeks", "lentils");
    }

    @Test
    void select_semanticSearchOnPgvector_flagsRecipesMatchingTheDesire() {
        indexAllRecipes();
        // Pool of 2: exactly the two closest recipes in pgvector get the semantic boost. Whether a
        // boosted recipe wins a given draw is probabilistic and covered by the unit tests.
        selector = new RecipeCandidateSelector(recipeRepository, recipeListService,
                new MealPlanService(mealPlanEntryRepository, recipeRepository), seasonalVegetableRepository,
                embeddingStore, embeddingModel,
                new PlannerProperties(28, 40, 20, 2.0, 1.5, 3.0, 2, 1.5, 0.0, 0.0, List.of("Plat principal"), true),
                new Random(11));

        List<RecipeCandidate> result = selector.select(new CandidateRequest(WEEK_START, Set.of(), Set.of(),
                "saumon ou cabillaud", 10));

        assertThat(result).filteredOn(RecipeCandidate::semanticMatch).extracting(RecipeCandidate::id)
                .containsExactlyInAnyOrder("salmon", "cod");
    }

    @Test
    void select_semanticSearchNeverSurfacesExcludedRecipes() {
        indexAllRecipes();

        List<RecipeCandidate> result = selector.select(new CandidateRequest(WEEK_START, Set.of("salmon"), Set.of(),
                "saumon", 10));

        assertThat(ids(result)).doesNotContain("salmon", "pie");
    }

    // ── helpers ─────────────────────────────────────────────────────────────────────────────

    private void save(String id, String name, int totalTime, Category category, String... ingredients) {
        Recipe recipe = new Recipe(id);
        recipe.setName(name);
        recipe.setTotalTimeMinutes(totalTime);
        recipe.setLastSyncedAt(java.time.Instant.now());
        recipe.getCategories().add(category);
        IngredientGroup group = new IngredientGroup(recipe, "Principal", 0);
        for (int i = 0; i < ingredients.length; i++) {
            group.getIngredients().add(new Ingredient(id + "-i" + i, group, ingredients[i], null, i));
        }
        recipe.getIngredientGroups().add(group);
        recipeRepository.save(recipe);
    }

    private void indexAllRecipes() {
        List<TextSegment> segments = recipeRepository.findAll().stream()
                .map(r -> TextSegment.from(r.getName(), Metadata.from("recipeId", r.getId())))
                .toList();
        embeddingStore.addAll(embeddingModel.embedAll(segments).content(), segments);
    }

    private static List<String> ids(List<RecipeCandidate> candidates) {
        return candidates.stream().map(RecipeCandidate::id).toList();
    }

    /** One dimension per keyword, plus a constant one so that no vector is null. */
    private static final class KeywordEmbeddingModel implements EmbeddingModel {
        @Override
        public Response<List<Embedding>> embedAll(List<TextSegment> segments) {
            return Response.from(segments.stream().map(s -> embed(s.text()).content()).toList());
        }

        @Override
        public Response<Embedding> embed(String text) {
            float[] vector = new float[1024];
            for (int i = 0; i < KEYWORDS.size(); i++) {
                if (IngredientMatcher.of(KEYWORDS.get(i)).matches(text)) {
                    vector[i] = 1f;
                }
            }
            vector[1023] = 0.1f;
            return Response.from(Embedding.from(vector));
        }
    }
}
