package fr.seblaporte.kitchenvault.ai.service;

import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.store.embedding.EmbeddingMatch;
import dev.langchain4j.store.embedding.EmbeddingSearchRequest;
import dev.langchain4j.store.embedding.EmbeddingStore;
import fr.seblaporte.kitchenvault.ai.error.AiFailure;
import fr.seblaporte.kitchenvault.entity.Recipe;
import fr.seblaporte.kitchenvault.generated.model.AiErrorCode;
import fr.seblaporte.kitchenvault.repository.RecipeRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.List;

@Service
public class RecipeEmbeddingService {

    private static final Logger log = LoggerFactory.getLogger(RecipeEmbeddingService.class);
    /** OVH AI Endpoints accepts at most 25 texts per embedding request. */
    private static final int EMBEDDING_BATCH_SIZE = 25;

    private final RecipeRepository recipeRepository;
    private final EmbeddingModel embeddingModel;
    private final EmbeddingStore<TextSegment> embeddingStore;
    private final EmbeddingIndexRunStore runStore;
    private final TransactionOperations readOnlyTransactions;

    public RecipeEmbeddingService(
            RecipeRepository recipeRepository,
            EmbeddingModel embeddingModel,
            EmbeddingStore<TextSegment> embeddingStore,
            EmbeddingIndexRunStore runStore,
            PlatformTransactionManager transactionManager) {
        this.recipeRepository = recipeRepository;
        this.embeddingModel = embeddingModel;
        this.embeddingStore = embeddingStore;
        this.runStore = runStore;
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setReadOnly(true);
        this.readOnlyTransactions = template;
    }

    @Async
    public void indexAllRecipes() {
        indexAllRecipesNow();
    }

    /**
     * Réindexe tout le catalogue et enregistre le résultat (succès, ou échec et sa cause) pour
     * l'admin. Les recettes sont lues dans une transaction courte : les appels au modèle
     * d'embedding se font hors transaction.
     */
    public void indexAllRecipesNow() {
        log.info("Starting recipe embedding indexation");
        long runId = runStore.start();
        try {
            List<TextSegment> segments = readOnlyTransactions.execute(status ->
                    recipeRepository.findAll().stream().map(this::toTextSegment).toList());

            List<Embedding> embeddings = new ArrayList<>();
            for (int i = 0; i < segments.size(); i += EMBEDDING_BATCH_SIZE) {
                List<TextSegment> chunk = segments.subList(i, Math.min(i + EMBEDDING_BATCH_SIZE, segments.size()));
                embeddings.addAll(embeddingModel.embedAll(chunk).content());
            }

            embeddingStore.removeAll();
            if (!segments.isEmpty()) {
                embeddingStore.addAll(embeddings, segments);
            }
            runStore.succeed(runId, segments.size());
            log.info("Indexed {} recipes", segments.size());
        } catch (Exception e) {
            AiErrorCode code = AiFailure.classify(e);
            runStore.fail(runId, code, e.getMessage());
            log.error("Failed to index recipes ({}): {}", code, e.getMessage(), e);
        }
    }

    public List<EmbeddingMatch<TextSegment>> searchSimilar(String query, int maxResults) {
        Embedding queryEmbedding = embeddingModel.embed(query).content();
        return embeddingStore.search(EmbeddingSearchRequest.builder()
                .queryEmbedding(queryEmbedding)
                .maxResults(maxResults)
                .build()).matches();
    }

    private TextSegment toTextSegment(Recipe recipe) {
        return TextSegment.from(RecipeEmbeddingText.of(recipe),
                dev.langchain4j.data.document.Metadata.from("recipeId", recipe.getId()));
    }
}
