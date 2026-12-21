package fr.seblaporte.kitchenvault.ai.planner;

import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.store.embedding.EmbeddingMatch;
import dev.langchain4j.store.embedding.EmbeddingSearchRequest;
import dev.langchain4j.store.embedding.EmbeddingStore;
import dev.langchain4j.store.embedding.filter.MetadataFilterBuilder;
import fr.seblaporte.kitchenvault.config.AiProperties;
import fr.seblaporte.kitchenvault.config.AiProperties.PlannerProperties;
import fr.seblaporte.kitchenvault.entity.Recipe;
import fr.seblaporte.kitchenvault.entity.RecipeListRole;
import fr.seblaporte.kitchenvault.entity.SeasonalVegetable;
import fr.seblaporte.kitchenvault.repository.RecipeRepository;
import fr.seblaporte.kitchenvault.repository.SeasonalVegetableRepository;
import fr.seblaporte.kitchenvault.service.MealPlanService;
import fr.seblaporte.kitchenvault.service.RecipeListService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.random.RandomGenerator;
import java.util.stream.Collectors;

/**
 * Choisit, en code et non par le LLM, les recettes soumises au planificateur hebdomadaire.
 *
 * <p><b>Filtres stricts</b> (une recette écartée n'est jamais proposée) : liste « à éviter »,
 * recettes déjà dans la semaine, recettes qui ne sont pas des plats (desserts, apéritifs…),
 * ingrédients refusés par l'utilisateur, durée maximale exigée.
 *
 * <p><b>Paliers</b>, du plus souhaitable au dernier recours :
 * <ol>
 *   <li>recettes non planifiées dans la fenêtre de rotation et pas encore proposées dans la conversation ;</li>
 *   <li>recettes planifiées récemment (si le catalogue frais ne suffit pas) ;</li>
 *   <li>recettes déjà proposées dans la conversation (si vraiment rien d'autre).</li>
 * </ol>
 *
 * <p><b>Tirage</b> : dans le premier palier, une part minimale est réservée aux recettes « à
 * découvrir » puis aux favoris ; le reste est un tirage aléatoire pondéré (favoris, à découvrir,
 * légumes de saison, proximité avec l'envie exprimée). Une recette mieux classée a plus de chances
 * d'être retenue, sans jamais monopoliser les propositions d'une semaine sur l'autre.
 */
@Component
public class RecipeCandidateSelector {

    private static final Logger log = LoggerFactory.getLogger(RecipeCandidateSelector.class);
    static final String RECIPE_ID_KEY = "recipeId";
    private static final int MONTHS_IN_YEAR = 12;

    private final RecipeRepository recipeRepository;
    private final RecipeListService recipeListService;
    private final MealPlanService mealPlanService;
    private final SeasonalVegetableRepository seasonalVegetableRepository;
    private final EmbeddingStore<TextSegment> embeddingStore;
    private final EmbeddingModel embeddingModel;
    private final PlannerProperties properties;
    private final RandomGenerator random;

    @Autowired
    public RecipeCandidateSelector(RecipeRepository recipeRepository,
                                   RecipeListService recipeListService,
                                   MealPlanService mealPlanService,
                                   SeasonalVegetableRepository seasonalVegetableRepository,
                                   EmbeddingStore<TextSegment> embeddingStore,
                                   EmbeddingModel embeddingModel,
                                   AiProperties aiProperties) {
        this(recipeRepository, recipeListService, mealPlanService, seasonalVegetableRepository,
                embeddingStore, embeddingModel, aiProperties.planner(), RandomGenerator.getDefault());
    }

    RecipeCandidateSelector(RecipeRepository recipeRepository,
                            RecipeListService recipeListService,
                            MealPlanService mealPlanService,
                            SeasonalVegetableRepository seasonalVegetableRepository,
                            EmbeddingStore<TextSegment> embeddingStore,
                            EmbeddingModel embeddingModel,
                            PlannerProperties properties,
                            RandomGenerator random) {
        this.recipeRepository = recipeRepository;
        this.recipeListService = recipeListService;
        this.mealPlanService = mealPlanService;
        this.seasonalVegetableRepository = seasonalVegetableRepository;
        this.embeddingStore = embeddingStore;
        this.embeddingModel = embeddingModel;
        this.properties = properties;
        this.random = random;
    }

    public List<RecipeCandidate> select(CandidateRequest request) {
        if (request.count() <= 0) {
            return List.of();
        }

        Map<String, RecipeProfile> profiles = RecipeProfile.assemble(
                recipeRepository.findRecipeCategoryRows(), recipeRepository.findRecipeIngredientRows());

        Set<String> neverIds = new HashSet<>(recipeListService.getRejectedRecipeIds());
        neverIds.addAll(request.excludedIds());
        List<IngredientMatcher> refused = request.excludedIngredients().stream().map(IngredientMatcher::of).toList();
        profiles.values().stream()
                .filter(p -> !p.isMeal(properties.mealCategoryPrefixes())
                        || !p.fitsWithin(request.maxTotalMinutes())
                        || refused.stream().anyMatch(p::mentions))
                .map(RecipeProfile::id)
                .forEach(neverIds::add);

        List<String> allowed = profiles.keySet().stream().filter(id -> !neverIds.contains(id)).toList();

        Set<String> recentIds = recentlyPlannedIds(request.weekStart());
        Set<String> proposed = request.alreadyProposedIds();
        List<String> fresh = allowed.stream().filter(id -> !recentIds.contains(id) && !proposed.contains(id)).toList();
        List<String> recent = allowed.stream().filter(id -> recentIds.contains(id) && !proposed.contains(id)).toList();
        List<String> alreadyProposed = allowed.stream().filter(proposed::contains).toList();

        Set<String> favorites = recipeListService.getFavoriteRecipeIds();
        Set<String> discoveries = recipeListService.getDiscoveryRecipeIds();
        Map<String, List<String>> seasonal = seasonalIngredients(request.weekStart(), profiles, allowed);
        Map<String, Double> semanticBoosts = request.hasSemanticQuery()
                ? semanticBoosts(request.semanticQuery(), neverIds)
                : Map.of();

        Function<String, Double> weight = id -> {
            double roleWeight = favorites.contains(id) ? properties.favoriteWeight()
                    : discoveries.contains(id) ? properties.discoveryWeight()
                    : 1.0;
            double seasonalWeight = seasonal.containsKey(id) ? properties.seasonalWeight() : 1.0;
            return roleWeight * seasonalWeight
                    * (1.0 + properties.semanticWeight() * semanticBoosts.getOrDefault(id, 0.0));
        };

        List<String> selected = new ArrayList<>(request.count());
        selected.addAll(drawFreshTier(fresh, favorites, discoveries, weight, request.count()));
        for (List<String> tier : List.of(recent, alreadyProposed)) {
            int missing = request.count() - selected.size();
            if (missing <= 0) {
                break;
            }
            selected.addAll(weightedSample(tier, weight, missing));
        }

        log.debug("Candidate selection for week {}: {} catalog, {} filtered out, {} fresh, {} recent, "
                        + "{} already proposed, {} seasonal, {} semantic matches -> {} selected",
                request.weekStart(), profiles.size(), profiles.size() - allowed.size(), fresh.size(),
                recent.size(), alreadyProposed.size(), seasonal.size(), semanticBoosts.size(), selected.size());

        Map<String, Recipe> recipesById = recipeRepository.findAllById(selected).stream()
                .collect(Collectors.toMap(Recipe::getId, Function.identity()));

        return selected.stream()
                .filter(recipesById::containsKey)
                .map(id -> new RecipeCandidate(
                        recipesById.get(id),
                        favorites.contains(id) ? RecipeListRole.FAVORITES
                                : discoveries.contains(id) ? RecipeListRole.DISCOVERY
                                : null,
                        semanticBoosts.containsKey(id),
                        recentIds.contains(id),
                        seasonal.getOrDefault(id, List.of())))
                .toList();
    }

    /**
     * Quotas puis tirage pondéré dans le palier frais. Les quotas garantissent que les recettes
     * « à découvrir », souvent peu nombreuses, apparaissent vraiment ; l'ordre final est mélangé
     * pour ne pas induire de biais de position chez le LLM.
     */
    private List<String> drawFreshTier(List<String> fresh, Set<String> favorites, Set<String> discoveries,
                                       Function<String, Double> weight, int count) {
        List<String> drawn = new ArrayList<>();
        drawn.addAll(weightedSample(fresh.stream().filter(discoveries::contains).toList(), weight,
                quota(properties.discoveryQuota(), count)));
        drawn.addAll(weightedSample(fresh.stream().filter(favorites::contains).filter(id -> !drawn.contains(id)).toList(),
                weight, quota(properties.favoriteQuota(), count)));
        Set<String> alreadyDrawn = new HashSet<>(drawn);
        drawn.addAll(weightedSample(fresh.stream().filter(id -> !alreadyDrawn.contains(id)).toList(), weight,
                count - drawn.size()));
        Collections.shuffle(drawn, java.util.Random.from(random));
        return drawn;
    }

    private static int quota(double share, int count) {
        return (int) Math.round(share * count);
    }

    private Set<String> recentlyPlannedIds(LocalDate weekStart) {
        if (properties.rotationDays() <= 0) {
            return Set.of();
        }
        LocalDate from = weekStart.minusDays(properties.rotationDays());
        LocalDate to = weekStart.plusDays(6L + properties.rotationDays());
        return mealPlanService.getPlannedRecipeIds(from, to);
    }

    /**
     * Légumes de saison (mois du milieu de la semaine) présents sous forme fraîche dans chaque
     * recette. Les légumes disponibles toute l'année ne distinguent rien et sont ignorés.
     */
    private Map<String, List<String>> seasonalIngredients(LocalDate weekStart, Map<String, RecipeProfile> profiles,
                                                          List<String> allowed) {
        int month = weekStart.plusDays(3).getMonthValue();
        Map<String, IngredientMatcher> vegetables = new LinkedHashMap<>();
        for (SeasonalVegetable vegetable : seasonalVegetableRepository.findByMonth(month)) {
            if (vegetable.getMonths().length < MONTHS_IN_YEAR) {
                vegetables.put(vegetable.getName(), IngredientMatcher.of(vegetable.getName()));
            }
        }
        if (vegetables.isEmpty()) {
            return Map.of();
        }
        Map<String, List<String>> result = new HashMap<>();
        for (String id : allowed) {
            List<String> freshIngredients = profiles.get(id).ingredients().stream()
                    .filter(name -> !IngredientMatcher.isProcessed(name))
                    .toList();
            List<String> matched = vegetables.entrySet().stream()
                    .filter(e -> freshIngredients.stream().anyMatch(e.getValue()::matches))
                    .map(Map.Entry::getKey)
                    .toList();
            if (!matched.isEmpty()) {
                result.put(id, matched);
            }
        }
        return result;
    }

    /**
     * Bonus de 0 à 1 selon le rang de la recette dans la recherche vectorielle sur l'envie
     * exprimée. Le rang plutôt que le score brut : les scores cosinus sont tassés et leur
     * échelle dépend de la longueur de la requête. En cas d'échec du modèle d'embedding, on
     * planifie sans bonus plutôt que d'échouer.
     */
    private Map<String, Double> semanticBoosts(String query, Set<String> neverIds) {
        try {
            var requestBuilder = EmbeddingSearchRequest.builder()
                    .queryEmbedding(embeddingModel.embed(query).content())
                    .maxResults(properties.semanticPoolSize())
                    .minScore(0.0);
            if (!neverIds.isEmpty()) {
                requestBuilder.filter(MetadataFilterBuilder.metadataKey(RECIPE_ID_KEY).isNotIn(neverIds));
            }
            List<EmbeddingMatch<TextSegment>> matches = embeddingStore.search(requestBuilder.build()).matches();
            Map<String, Double> boosts = new HashMap<>();
            for (int rank = 0; rank < matches.size(); rank++) {
                String id = matches.get(rank).embedded().metadata().getString(RECIPE_ID_KEY);
                if (id != null) {
                    boosts.putIfAbsent(id, 1.0 - (double) rank / matches.size());
                }
            }
            return boosts;
        } catch (RuntimeException e) {
            log.warn("Semantic search failed for planner query '{}', continuing without semantic boost: {}",
                    query, e.getMessage());
            return Map.of();
        }
    }

    /**
     * Tirage pondéré sans remise (Efraimidis–Spirakis) : chaque élément reçoit la clé
     * {@code -ln(u) / poids} et on garde les plus petites. La probabilité d'être tiré est
     * proportionnelle au poids, en une seule passe.
     */
    List<String> weightedSample(List<String> ids, Function<String, Double> weight, int count) {
        if (ids.isEmpty() || count <= 0) {
            return List.of();
        }
        record Keyed(String id, double key) {}
        return ids.stream()
                .map(id -> new Keyed(id, -Math.log(1.0 - random.nextDouble()) / weight.apply(id)))
                .sorted(Comparator.comparingDouble(Keyed::key))
                .limit(count)
                .map(Keyed::id)
                .toList();
    }
}
