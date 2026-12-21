package fr.seblaporte.kitchenvault.ai.config;

import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.memory.chat.MessageWindowChatMemory;
import dev.langchain4j.model.chat.Capability;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.openai.OpenAiChatModel;
import dev.langchain4j.model.openai.OpenAiEmbeddingModel;
import dev.langchain4j.rag.content.retriever.ContentRetriever;
import dev.langchain4j.service.AiServices;
import dev.langchain4j.store.embedding.EmbeddingStore;
import dev.langchain4j.store.embedding.pgvector.PgVectorEmbeddingStore;
import dev.langchain4j.store.memory.chat.ChatMemoryStore;
import fr.seblaporte.kitchenvault.ai.agent.IngredientCategorizationAgent;
import fr.seblaporte.kitchenvault.ai.agent.PlannerIntentAgent;
import fr.seblaporte.kitchenvault.ai.agent.RecipeSuggestionAgent;
import fr.seblaporte.kitchenvault.ai.agent.WeeklyMealPlanAgent;
import fr.seblaporte.kitchenvault.ai.memory.PostgresChatMemoryStore;
import fr.seblaporte.kitchenvault.ai.service.DiversifiedRecipeContentRetriever;
import fr.seblaporte.kitchenvault.config.AiProperties;
import fr.seblaporte.kitchenvault.service.RecipeListService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

import javax.sql.DataSource;
import java.util.random.RandomGenerator;

/**
 * Modèles et agents IA. Les agents sont de simples AI Services LangChain4J (pas de système
 * multi-agents) : {@code AgenticServices.agentBuilder} émettait un avertissement à chaque appel.
 */
@Configuration
public class AiConfig {

    private final AiProperties aiProperties;

    public AiConfig(AiProperties aiProperties) {
        this.aiProperties = aiProperties;
    }

    /** Deterministic model (temperature 0): intent extraction, shopping list, recipe suggestions. */
    @Bean
    @Primary
    public ChatModel chatModel() {
        return buildChatModel(0.0);
    }

    /** Slightly creative model for arranging the week. */
    @Bean
    public ChatModel weeklyPlanChatModel() {
        return buildChatModel(0.3);
    }

    private ChatModel buildChatModel(double temperature) {
        AiProperties.OvhProperties ovh = aiProperties.ovh();
        OpenAiChatModel.OpenAiChatModelBuilder builder = OpenAiChatModel.builder()
                .baseUrl(ovh.baseUrl())
                .apiKey(ovh.apiKey())
                .modelName(ovh.modelName())
                .temperature(temperature)
                .timeout(ovh.timeout())
                .maxRetries(ovh.maxRetries())
                .logRequests(ovh.logRequests())
                .logResponses(ovh.logRequests());
        if (ovh.strictJsonSchema()) {
            // The provider then constrains decoding to the JSON schema LangChain4J derives from the
            // agent's return type, instead of only asking for it in the prompt.
            builder.supportedCapabilities(Capability.RESPONSE_FORMAT_JSON_SCHEMA).strictJsonSchema(true);
        }
        if (ovh.reasoningEffort() != null) {
            builder.reasoningEffort(ovh.reasoningEffort());
        }
        return builder.build();
    }

    @Bean
    public EmbeddingModel embeddingModel() {
        AiProperties.OvhEmbeddingProperties embedding = aiProperties.ovhEmbedding();
        return OpenAiEmbeddingModel.builder()
                .baseUrl(embedding.baseUrl())
                .apiKey(embedding.apiKey())
                .modelName(embedding.modelName())
                .timeout(embedding.timeout())
                .maxRetries(embedding.maxRetries())
                .logRequests(embedding.logRequests())
                .logResponses(embedding.logRequests())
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

        return AiServices.builder(RecipeSuggestionAgent.class)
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
    public WeeklyMealPlanAgent weeklyMealPlanAgent(ChatModel weeklyPlanChatModel, PostgresChatMemoryStore chatMemoryStore) {
        return weeklyMealPlanAgent(weeklyPlanChatModel, chatMemoryStore, 40);
    }

    /**
     * No RAG here: candidate recipes are selected in code (RecipeCandidateSelector) and passed in
     * the system message, which the memory keeps only once (the latest replaces the previous).
     * The memory therefore holds the raw conversation plus a single, current context.
     */
    public static WeeklyMealPlanAgent weeklyMealPlanAgent(ChatModel model,
                                                   ChatMemoryStore store,
                                                   int maxMessages) {
        return AiServices.builder(WeeklyMealPlanAgent.class)
                .chatModel(model)
                .chatMemoryProvider(sessionId -> MessageWindowChatMemory.builder()
                        .id(sessionId)
                        .maxMessages(maxMessages)
                        .alwaysKeepSystemMessageFirst(true)
                        .chatMemoryStore(store)
                        .build())
                .build();
    }

    @Bean
    public PlannerIntentAgent plannerIntentAgent(ChatModel chatModel) {
        // Stateless, deterministic extraction: no memory, temperature 0 chat model.
        return AiServices.builder(PlannerIntentAgent.class)
                .chatModel(chatModel)
                .build();
    }

    @Bean
    public IngredientCategorizationAgent ingredientCategorizationAgent(ChatModel chatModel) {
        return AiServices.builder(IngredientCategorizationAgent.class)
                .chatModel(chatModel)
                .build();
    }

}
