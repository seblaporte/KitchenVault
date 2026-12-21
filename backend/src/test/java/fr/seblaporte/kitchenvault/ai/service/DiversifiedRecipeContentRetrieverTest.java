package fr.seblaporte.kitchenvault.ai.service;

import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.output.Response;
import dev.langchain4j.rag.content.Content;
import dev.langchain4j.rag.query.Query;
import dev.langchain4j.store.embedding.EmbeddingMatch;
import dev.langchain4j.store.embedding.EmbeddingSearchRequest;
import dev.langchain4j.store.embedding.EmbeddingSearchResult;
import dev.langchain4j.store.embedding.EmbeddingStore;
import fr.seblaporte.kitchenvault.service.RecipeListService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DiversifiedRecipeContentRetrieverTest {

    @Mock EmbeddingStore<TextSegment> embeddingStore;
    @Mock EmbeddingModel embeddingModel;
    @Mock RecipeListService recipeListService;

    private DiversifiedRecipeContentRetriever retriever;

    @BeforeEach
    void setUp() {
        retriever = new DiversifiedRecipeContentRetriever(embeddingStore, embeddingModel, recipeListService,
                new Random(42), 30, 8, 5.0, 1.5);
        when(embeddingModel.embed(anyString())).thenReturn(Response.from(Embedding.from(new float[]{1f})));
        when(recipeListService.getRejectedRecipeIds()).thenReturn(Set.of());
        when(recipeListService.getFavoriteRecipeIds()).thenReturn(Set.of());
        stubMatches(30);
    }

    @Test
    void retrieve_returnsAtMostMaxResults_sortedByRelevance() {
        List<Content> contents = retriever.retrieve(Query.from("plat de pâtes"));

        assertThat(contents).hasSize(8);
        List<Integer> ranks = contents.stream().map(c -> rank(c)).toList();
        assertThat(ranks).isSorted();
    }

    @Test
    void retrieve_prefixesTheIdForTheLlm_andKeepsMetadata() {
        Content first = retriever.retrieve(Query.from("pâtes")).get(0);

        assertThat(first.textSegment().text()).startsWith("ID: r" + rank(first) + ". Recette " + rank(first));
        assertThat(first.textSegment().metadata().getString("recipeId")).isEqualTo("r" + rank(first));
    }

    @Test
    void retrieve_excludesRejectedRecipesAtSearchLevel_andSearchesAWiderPool() {
        when(recipeListService.getRejectedRecipeIds()).thenReturn(Set.of("bad"));

        retriever.retrieve(Query.from("pâtes"));

        ArgumentCaptor<EmbeddingSearchRequest> captor = ArgumentCaptor.forClass(EmbeddingSearchRequest.class);
        verify(embeddingStore).search(captor.capture());
        assertThat(captor.getValue().maxResults()).isEqualTo(30);
        assertThat(captor.getValue().filter()).isNotNull();
        assertThat(captor.getValue().filter().toString()).contains("bad");
    }

    @Test
    void retrieve_tagsFavorites() {
        when(recipeListService.getFavoriteRecipeIds()).thenReturn(Set.of("r0"));
        stubMatches(1);

        assertThat(retriever.retrieve(Query.from("x")).get(0).textSegment().text()).endsWith("[Recette favorite]");
    }

    @Test
    void retrieve_favorsTopResults_butVariesFromOneCallToTheNext() {
        Map<Integer, Integer> hits = new HashMap<>();
        Set<List<Integer>> distinctAnswers = new java.util.HashSet<>();
        int runs = 300;
        for (int i = 0; i < runs; i++) {
            List<Integer> ranks = retriever.retrieve(Query.from("pâtes")).stream().map(c -> rank(c)).toList();
            ranks.forEach(r -> hits.merge(r, 1, Integer::sum));
            distinctAnswers.add(ranks);
        }

        // The best match is almost always there, the 20th almost never.
        assertThat(hits.getOrDefault(0, 0)).isGreaterThan((int) (runs * 0.9));
        assertThat(hits.getOrDefault(20, 0)).isLessThan((int) (runs * 0.1));
        // ... yet the same question does not always get the same answer.
        assertThat(distinctAnswers).hasSizeGreaterThan(10);
    }

    @Test
    void retrieve_noMatch_returnsEmpty() {
        stubMatches(0);

        assertThat(retriever.retrieve(Query.from("x"))).isEmpty();
    }

    private void stubMatches(int count) {
        List<EmbeddingMatch<TextSegment>> matches = IntStream.range(0, count)
                .mapToObj(i -> new EmbeddingMatch<>(0.9 - i * 0.01, "e" + i, null,
                        TextSegment.from("Recette " + i + ".", Metadata.from("recipeId", "r" + i))))
                .toList();
        when(embeddingStore.search(any())).thenReturn(new EmbeddingSearchResult<>(matches));
    }

    private static int rank(Content content) {
        return Integer.parseInt(content.textSegment().metadata().getString("recipeId").substring(1));
    }
}
