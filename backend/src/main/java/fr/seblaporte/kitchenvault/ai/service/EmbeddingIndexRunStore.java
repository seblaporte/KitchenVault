package fr.seblaporte.kitchenvault.ai.service;

import fr.seblaporte.kitchenvault.generated.model.AiErrorCode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;

/**
 * Historique des indexations d'embeddings et taille de l'index : rend visibles en admin les
 * échecs d'indexation, qui sinon n'apparaissent que dans les logs.
 */
@Component
public class EmbeddingIndexRunStore {

    private static final int MAX_ERROR_LENGTH = 1000;

    public enum Status { RUNNING, SUCCESS, FAILED }

    public record Run(Instant startedAt, Instant completedAt, Status status, Integer indexedRecipes,
                      AiErrorCode errorCode, String errorMessage) {}

    private final JdbcTemplate jdbc;

    public EmbeddingIndexRunStore(DataSource dataSource) {
        this.jdbc = new JdbcTemplate(dataSource);
    }

    public long start() {
        GeneratedKeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO embedding_index_run (started_at, status) VALUES (?, ?)",
                    new String[] {"id"});
            ps.setTimestamp(1, Timestamp.from(Instant.now()));
            ps.setString(2, Status.RUNNING.name());
            return ps;
        }, keys);
        return keys.getKey().longValue();
    }

    public void succeed(long runId, int indexedRecipes) {
        jdbc.update("UPDATE embedding_index_run SET status = ?, completed_at = ?, indexed_recipes = ? WHERE id = ?",
                Status.SUCCESS.name(), Timestamp.from(Instant.now()), indexedRecipes, runId);
    }

    public void fail(long runId, AiErrorCode code, String message) {
        String truncated = message != null && message.length() > MAX_ERROR_LENGTH
                ? message.substring(0, MAX_ERROR_LENGTH) : message;
        jdbc.update("UPDATE embedding_index_run SET status = ?, completed_at = ?, error_code = ?, error_message = ? WHERE id = ?",
                Status.FAILED.name(), Timestamp.from(Instant.now()), code.getValue(), truncated, runId);
    }

    public Optional<Run> latest() {
        return jdbc.query("""
                        SELECT started_at, completed_at, status, indexed_recipes, error_code, error_message
                        FROM embedding_index_run ORDER BY id DESC LIMIT 1""",
                (rs, i) -> new Run(
                        rs.getTimestamp("started_at").toInstant(),
                        Optional.ofNullable(rs.getTimestamp("completed_at")).map(Timestamp::toInstant).orElse(null),
                        Status.valueOf(rs.getString("status")),
                        (Integer) rs.getObject("indexed_recipes"),
                        Optional.ofNullable(rs.getString("error_code")).map(AiErrorCode::fromValue).orElse(null),
                        rs.getString("error_message")))
                .stream().findFirst();
    }

    /** Recipes currently in the vector index (one segment per recipe). */
    public long countIndexedRecipes() {
        Long count = jdbc.queryForObject("SELECT count(*) FROM recipe_embedding_store", Long.class);
        return count == null ? 0 : count;
    }
}
