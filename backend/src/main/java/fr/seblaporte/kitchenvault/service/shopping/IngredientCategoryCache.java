package fr.seblaporte.kitchenvault.service.shopping;

import fr.seblaporte.kitchenvault.entity.ShoppingCategory;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;

/** Rayon déjà attribué à chaque ingrédient, par clé normalisée ({@code IngredientMatcher.key}). */
@Component
public class IngredientCategoryCache {

    private final NamedParameterJdbcTemplate jdbc;

    public IngredientCategoryCache(DataSource dataSource) {
        this.jdbc = new NamedParameterJdbcTemplate(dataSource);
    }

    public Map<String, ShoppingCategory> findAll(Collection<String> keys) {
        Map<String, ShoppingCategory> categories = new HashMap<>();
        if (keys.isEmpty()) {
            return categories;
        }
        jdbc.query("SELECT ingredient_key, category FROM ingredient_category WHERE ingredient_key IN (:keys)",
                new MapSqlParameterSource("keys", keys),
                rs -> {
                    categories.put(rs.getString("ingredient_key"), ShoppingCategory.valueOf(rs.getString("category")));
                });
        return categories;
    }

    public void saveAll(Map<String, ShoppingCategory> categories) {
        categories.forEach((key, category) -> jdbc.update("""
                        INSERT INTO ingredient_category (ingredient_key, category) VALUES (:key, :category)
                        ON CONFLICT (ingredient_key) DO NOTHING""",
                new MapSqlParameterSource("key", key).addValue("category", category.name())));
    }
}
