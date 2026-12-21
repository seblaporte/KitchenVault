package fr.seblaporte.kitchenvault.ai.service;

import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.rag.content.Content;
import dev.langchain4j.rag.content.retriever.ContentRetriever;
import dev.langchain4j.rag.query.Query;
import dev.langchain4j.store.embedding.EmbeddingMatch;
import dev.langchain4j.store.embedding.EmbeddingSearchRequest;
import dev.langchain4j.store.embedding.EmbeddingStore;
import dev.langchain4j.store.embedding.filter.MetadataFilterBuilder;
import fr.seblaporte.kitchenvault.ai.planner.WeightedSampling;
import fr.seblaporte.kitchenvault.service.RecipeListService;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.random.RandomGenerator;

/**
 * Recherche de recettes pour l'assistant de suggestions.
 *
 * <p>Au lieu de renvoyer toujours le même top-k de similarité, on prend un pool plus large de
 * recettes proches puis on en tire quelques-unes au hasard, avec une probabilité qui décroît
 * vite avec le rang : les plus pertinentes restent très majoritaires, mais deux questions
 * semblables n'obtiennent pas exactement les mêmes réponses. Les recettes de la liste
 * « à éviter » ne sont jamais présentées et les favorites sont légèrement favorisées.
 *
 * <p>L'identifiant n'est plus dans le texte indexé (il dégradait la similarité) : il est
 * ajouté ici, au contenu présenté au LLM, pour qu'il puisse le recopier dans sa réponse.
 */
public class DiversifiedRecipeContentRetriever implements ContentRetriever {

    static final String RECIPE_ID_KEY = "recipeId";

    private final EmbeddingStore<TextSegment> embeddingStore;
    private final EmbeddingModel embeddingModel;
    private final RecipeListService recipeListService;
    private final RandomGenerator random;
    private final int poolSize;
    private final int maxResults;
    private final double rankDecay;
    private final double favoriteWeight;

    /**
     * @param poolSize       nombre de recettes remontées par la recherche vectorielle
     * @param maxResults     nombre de recettes présentées au LLM
     * @param rankDecay      constante de décroissance du poids avec le rang ({@code exp(-rang / rankDecay)})
     * @param favoriteWeight multiplicateur de poids d'une recette favorite
     */
    public DiversifiedRecipeContentRetriever(EmbeddingStore<TextSegment> embeddingStore,
                                             EmbeddingModel embeddingModel,
                                             RecipeListService recipeListService,
                                             RandomGenerator random,
                                             int poolSize, int maxResults, double rankDecay, double favoriteWeight) {
        this.embeddingStore = embeddingStore;
        this.embeddingModel = embeddingModel;
        this.recipeListService = recipeListService;
        this.random = random;
        this.poolSize = poolSize;
        this.maxResults = maxResults;
        this.rankDecay = rankDecay;
        this.favoriteWeight = favoriteWeight;
    }

    @Override
    public List<Content> retrieve(Query query) {
        Set<String> rejected = recipeListService.getRejectedRecipeIds();
        var request = EmbeddingSearchRequest.builder()
                .queryEmbedding(embeddingModel.embed(query.text()).content())
                .maxResults(poolSize)
                .minScore(0.0);
        if (!rejected.isEmpty()) {
            request.filter(MetadataFilterBuilder.metadataKey(RECIPE_ID_KEY).isNotIn(rejected));
        }
        List<EmbeddingMatch<TextSegment>> matches = embeddingStore.search(request.build()).matches();

        Set<String> favorites = recipeListService.getFavoriteRecipeIds();
        Map<EmbeddingMatch<TextSegment>, Integer> ranks = new IdentityHashMap<>();
        for (int rank = 0; rank < matches.size(); rank++) {
            ranks.put(matches.get(rank), rank);
        }
        List<EmbeddingMatch<TextSegment>> drawn = new ArrayList<>(WeightedSampling.sample(matches,
                match -> Math.exp(-ranks.get(match) / rankDecay) * (favorites.contains(recipeId(match)) ? favoriteWeight : 1.0),
                maxResults, random));
        // Present them by relevance, most similar first.
        drawn.sort((a, b) -> Integer.compare(ranks.get(a), ranks.get(b)));

        return drawn.stream()
                .map(match -> toContent(match, favorites.contains(recipeId(match))))
                .toList();
    }

    private static String recipeId(EmbeddingMatch<TextSegment> match) {
        return match.embedded().metadata().getString(RECIPE_ID_KEY);
    }

    private static Content toContent(EmbeddingMatch<TextSegment> match, boolean favorite) {
        TextSegment segment = match.embedded();
        String text = "ID: " + recipeId(match) + ". " + segment.text() + (favorite ? " [Recette favorite]" : "");
        return Content.from(TextSegment.from(text, segment.metadata()));
    }
}
