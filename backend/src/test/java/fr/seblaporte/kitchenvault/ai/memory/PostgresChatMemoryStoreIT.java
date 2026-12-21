package fr.seblaporte.kitchenvault.ai.memory;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.UserMessage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.junit.jupiter.Testcontainers;

import javax.sql.DataSource;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Sur PostgreSQL réel : {@code NOW()} est constant pendant une transaction, donc tous les messages
 * réécrits par un même {@code updateMessages()} partagent leur {@code created_at}. H2 masque ce cas.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@Testcontainers
@Import(PostgresChatMemoryStore.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class PostgresChatMemoryStoreIT {

    @Autowired PostgresChatMemoryStore store;
    @Autowired DataSource dataSource;

    @BeforeEach
    void cleanUp() {
        new JdbcTemplate(dataSource).update("DELETE FROM chat_message");
    }

    @Test
    void getMessages_returnsMessagesInInsertionOrder_evenWithIdenticalTimestamps() {
        List<ChatMessage> messages = new ArrayList<>();
        IntStream.range(0, 10).forEach(i -> messages.add(
                i % 2 == 0 ? UserMessage.from("message " + i) : AiMessage.from("message " + i)));

        store.updateMessages("s-order", messages);

        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        Integer distinctTimestamps = jdbc.queryForObject(
                "SELECT count(DISTINCT created_at) FROM chat_message WHERE session_id = 's-order'", Integer.class);
        assertThat(distinctTimestamps).isEqualTo(1);
        // Rewrite the first message at the end of the table, same id and timestamp: with equal
        // timestamps, an order on created_at follows the physical order and returns it last.
        jdbc.update("""
                WITH first AS (DELETE FROM chat_message WHERE id = (SELECT min(id) FROM chat_message) RETURNING *)
                INSERT INTO chat_message (id, session_id, role, content, created_at)
                SELECT id, session_id, role, content, created_at FROM first""");
        assertThat(store.getMessages("s-order")).extracting(PostgresChatMemoryStoreIT::text)
                .containsExactly(IntStream.range(0, 10).mapToObj(i -> "message " + i).toArray(String[]::new));
    }

    @Test
    void updateMessages_onOneSession_leavesOtherSessionsUntouched() {
        store.updateMessages("planner", List.of(UserMessage.from("planifie ma semaine"), AiMessage.from("voici")));
        store.updateMessages("chat", List.of(UserMessage.from("une idée de dessert ?")));

        store.updateMessages("chat", List.of(UserMessage.from("une idée de dessert ?"), AiMessage.from("tarte")));

        assertThat(store.getMessages("planner")).extracting(PostgresChatMemoryStoreIT::text)
                .containsExactly("planifie ma semaine", "voici");
        assertThat(store.getMessages("chat")).hasSize(2);
    }

    private static String text(ChatMessage message) {
        return message instanceof UserMessage u ? u.singleText() : ((AiMessage) message).text();
    }
}
