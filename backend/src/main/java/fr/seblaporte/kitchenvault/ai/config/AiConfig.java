package fr.seblaporte.kitchenvault.ai.config;

import dev.langchain4j.agentic.AgenticServices;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.memory.chat.MessageWindowChatMemory;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.openai.OpenAiChatModel;
import dev.langchain4j.model.openai.OpenAiEmbeddingModel;
import dev.langchain4j.rag.content.retriever.ContentRetriever;
import dev.langchain4j.store.embedding.EmbeddingStore;
import dev.langchain4j.store.embedding.pgvector.PgVectorEmbeddingStore;
import fr.seblaporte.kitchenvault.ai.agent.PlannerIntentAgent;
import fr.seblaporte.kitchenvault.ai.agent.RecipeSuggestionAgent;
import fr.seblaporte.kitchenvault.ai.agent.ShoppingListConsolidationAgent;
import fr.seblaporte.kitchenvault.ai.agent.WeeklyMealPlanAgent;
import fr.seblaporte.kitchenvault.ai.memory.PostgresChatMemoryStore;
import fr.seblaporte.kitchenvault.ai.service.DiversifiedRecipeContentRetriever;
import fr.seblaporte.kitchenvault.config.AiProperties;
import fr.seblaporte.kitchenvault.service.RecipeListService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import javax.sql.DataSource;
import java.util.random.RandomGenerator;

@Configuration
public class AiConfig {

    private final AiProperties aiProperties;

    public AiConfig(AiProperties aiProperties) {
        this.aiProperties = aiProperties;
    }

    @Bean
    public ChatModel chatModel() {
        return OpenAiChatModel.builder()
                .baseUrl(aiProperties.ovh().baseUrl())
                .apiKey(aiProperties.ovh().apiKey())
                .modelName(aiProperties.ovh().modelName())
                .logRequests(true)
                .logResponses(true)
                .temperature(0.0)
                .build();
    }

    @Bean
    public EmbeddingModel embeddingModel() {
        return OpenAiEmbeddingModel.builder()
                .baseUrl(aiProperties.ovhEmbedding().baseUrl())
                .apiKey(aiProperties.ovhEmbedding().apiKey())
                .modelName(aiProperties.ovhEmbedding().modelName())
                .build();
    }

    @Bean
    public EmbeddingStore<TextSegment> embeddingStore(DataSource dataSource) {
        return PgVectorEmbeddingStore.datasourceBuilder()
                .datasource(dataSource)
                .table("recipe_embedding_store")
                .dimension(aiProperties.ovhEmbedding().dimension())
                .createTable(false)
                .build();
    }

    @Bean
    public ContentRetriever recipeSuggestionContentRetriever(
            EmbeddingStore<TextSegment> embeddingStore,
            EmbeddingModel embeddingModel,
            RecipeListService recipeListService) {
        // Pool of 30 nearest recipes, 8 drawn with a weight decaying fast with the rank: the most
        // relevant ones stay dominant, yet the same question doesn't always get the same answer.
        return new DiversifiedRecipeContentRetriever(embeddingStore, embeddingModel, recipeListService,
                RandomGenerator.getDefault(), 30, 8, 5.0, 1.5);
    }

    @Bean
    public RecipeSuggestionAgent recipeSuggestionAgent(
            ChatModel chatModel,
            PostgresChatMemoryStore chatMemoryStore,
            ContentRetriever recipeSuggestionContentRetriever) {

        return AgenticServices.agentBuilder(RecipeSuggestionAgent.class)
                .chatModel(chatModel)
                .contentRetriever(recipeSuggestionContentRetriever)
                .chatMemoryProvider(sessionId -> MessageWindowChatMemory.builder()
                        .id(sessionId)
                        .maxMessages(20)
                        .chatMemoryStore(chatMemoryStore)
                        .build())
                .build();
    }

    @Bean
    public ChatModel weeklyPlanChatModel() {
        return OpenAiChatModel.builder()
                .baseUrl(aiProperties.ovh().baseUrl())
                .apiKey(aiProperties.ovh().apiKey())
                .modelName(aiProperties.ovh().modelName())
                .logRequests(true)
                .logResponses(true)
                .temperature(0.3)
                .build();
    }

    @Bean
    public WeeklyMealPlanAgent weeklyMealPlanAgent(PostgresChatMemoryStore chatMemoryStore) {
        // No RAG here: candidate recipes are selected in code (RecipeCandidateSelector) and
        // injected into the prompt by WeeklyMealPlanService. A pure similarity top-k on the
        // user message returned the same recipes every week.
        return AgenticServices.agentBuilder(WeeklyMealPlanAgent.class)
                .chatModel(weeklyPlanChatModel())
                .chatMemoryProvider(sessionId -> MessageWindowChatMemory.builder()
                        .id(sessionId)
                        .maxMessages(40)
                        .chatMemoryStore(chatMemoryStore)
                        .build())
                .build();
    }

    @Bean
    public PlannerIntentAgent plannerIntentAgent() {
        // Stateless, deterministic extraction: no memory, temperature 0 chat model.
        return AgenticServices.agentBuilder(PlannerIntentAgent.class)
                .chatModel(chatModel())
                .build();
    }

    @Bean
    public ShoppingListConsolidationAgent shoppingListConsolidationAgent() {
        return AgenticServices.agentBuilder(ShoppingListConsolidationAgent.class)
                .chatModel(chatModel())
                .build();
    }

}
