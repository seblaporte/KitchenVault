package fr.seblaporte.kitchenvault.ai.service;

import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.output.Response;
import dev.langchain4j.store.embedding.EmbeddingSearchResult;
import dev.langchain4j.store.embedding.EmbeddingStore;
import fr.seblaporte.kitchenvault.entity.Recipe;
import fr.seblaporte.kitchenvault.repository.RecipeRepository;
import dev.langchain4j.exception.AuthenticationException;
import fr.seblaporte.kitchenvault.generated.model.AiErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.ArrayList;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class RecipeEmbeddingServiceTest {

    @Mock RecipeRepository recipeRepository;
    @Mock EmbeddingModel embeddingModel;
    @Mock EmbeddingStore<TextSegment> embeddingStore;
    @Mock EmbeddingIndexRunStore runStore;
    @Mock PlatformTransactionManager transactionManager;
    RecipeEmbeddingService service;

    @BeforeEach
    void setUp() {
        service = new RecipeEmbeddingService(recipeRepository, embeddingModel, embeddingStore, runStore, transactionManager);
        lenient().when(runStore.start()).thenReturn(7L);
    }

    @Test
    void indexAllRecipes_emptyRepository_doesNotCallEmbeddingModel() {
        when(recipeRepository.findAll()).thenReturn(List.of());

        service.indexAllRecipesNow();

        verify(embeddingStore).removeAll();
        verify(embeddingStore, never()).addAll(any(), any());
        verifyNoInteractions(embeddingModel);
        verify(runStore).succeed(7L, 0);
    }

    @Test
    @SuppressWarnings("unchecked")
    void indexAllRecipes_withRecipes_indexesAll() {
        Recipe recipe = new Recipe("r1");
        recipe.setName("Tarte aux pommes");
        recipe.setUtensils(new ArrayList<>());
        recipe.setNotes(new ArrayList<>());

        Embedding embedding = Embedding.from(new float[]{0.1f, 0.2f});
        when(recipeRepository.findAll()).thenReturn(List.of(recipe));
        when(embeddingModel.embedAll(any(List.class))).thenReturn(Response.from(List.of(embedding)));

        service.indexAllRecipesNow();

        verify(embeddingStore).removeAll();
        verify(embeddingStore).addAll(eq(List.of(embedding)), any());
        verify(runStore).succeed(7L, 1);
    }

    @Test
    @SuppressWarnings("unchecked")
    void indexAllRecipes_rejectedToken_recordsAnAuthenticationFailure_andKeepsTheIndex() {
        Recipe recipe = new Recipe("r1");
        recipe.setName("Tarte aux pommes");
        recipe.setUtensils(new ArrayList<>());
        recipe.setNotes(new ArrayList<>());
        when(recipeRepository.findAll()).thenReturn(List.of(recipe));
        when(embeddingModel.embedAll(any(List.class)))
                .thenThrow(new AuthenticationException("Forbidden: authentication failed."));

        service.indexAllRecipesNow();

        verify(runStore).fail(7L, AiErrorCode.AI_AUTHENTICATION_FAILED, "Forbidden: authentication failed.");
        verify(embeddingStore, never()).removeAll();
    }

    @Test
    @SuppressWarnings("unchecked")
    void searchSimilar_delegatesToStoreSearch() {
        Embedding queryEmbedding = Embedding.from(new float[]{0.1f});
        when(embeddingModel.embed(any(String.class))).thenReturn(Response.from(queryEmbedding));
        EmbeddingSearchResult<TextSegment> searchResult = mock(EmbeddingSearchResult.class);
        when(searchResult.matches()).thenReturn(List.of());
        when(embeddingStore.search(any())).thenReturn(searchResult);

        service.searchSimilar("recette rapide", 5);

        verify(embeddingStore).search(any());
    }
}
