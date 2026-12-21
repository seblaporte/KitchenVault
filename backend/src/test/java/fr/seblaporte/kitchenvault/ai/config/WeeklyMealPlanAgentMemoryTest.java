package fr.seblaporte.kitchenvault.ai.config;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.Capability;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.store.memory.chat.InMemoryChatMemoryStore;
import fr.seblaporte.kitchenvault.ai.agent.WeeklyMealPlanAgent;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Le contexte du tour (planning, contraintes, candidates) passe dans le message système : la
 * mémoire n'en garde qu'une version et ne stocke que le texte brut des messages de l'utilisateur.
 */
class WeeklyMealPlanAgentMemoryTest {

    private final List<ChatRequest> requests = new ArrayList<>();

    private final ChatModel model = new ChatModel() {
        @Override
        public ChatResponse doChat(ChatRequest request) {
            requests.add(request);
            return ChatResponse.builder()
                    .aiMessage(AiMessage.from("""
                            {"reply":"Ok","quickActions":[],"mealAssignments":[],"action":null}"""))
                    .build();
        }

        @Override
        public Set<Capability> supportedCapabilities() {
            return Set.of(Capability.RESPONSE_FORMAT_JSON_SCHEMA);
        }
    };

    @Test
    void memoryKeepsOnlyTheLatestContext_andRawUserMessages() {
        InMemoryChatMemoryStore store = new InMemoryChatMemoryStore();
        WeeklyMealPlanAgent agent = AiConfig.weeklyMealPlanAgent(model, store, 40);

        for (int turn = 1; turn <= 4; turn++) {
            agent.chat("s-1", "[Recettes candidates]\nid: r" + turn + " | Recette " + turn, "message " + turn);
        }

        List<ChatMessage> memory = store.getMessages("s-1");
        assertThat(memory).filteredOn(SystemMessage.class::isInstance).hasSize(1);
        assertThat(memory.getFirst()).isInstanceOf(SystemMessage.class);
        assertThat(((SystemMessage) memory.getFirst()).text()).contains("id: r4 | Recette 4").doesNotContain("id: r3");
        assertThat(memory).filteredOn(UserMessage.class::isInstance)
                .extracting(m -> ((UserMessage) m).singleText())
                .containsExactly("message 1", "message 2", "message 3", "message 4");
        assertThat(memory.stream().filter(m -> !(m instanceof SystemMessage)).map(Object::toString))
                .noneMatch(text -> text.contains("[Recettes candidates]"));

        // What the LLM receives on the last turn: only the current candidates, the whole raw conversation.
        String lastPrompt = requests.getLast().messages().toString();
        assertThat(lastPrompt).contains("id: r4", "message 1", "message 4")
                .doesNotContain("id: r1", "id: r2", "id: r3");
    }
}
