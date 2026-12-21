package fr.seblaporte.kitchenvault.ai.planner;

import fr.seblaporte.kitchenvault.repository.RecipeCategoryRow;
import fr.seblaporte.kitchenvault.repository.RecipeIngredientRow;
import org.springframework.lang.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Vue minimale d'une recette pour le filtrage des candidates (catégories, durée, ingrédients),
 * chargée par projections pour ne pas hydrater tout le graphe JPA du catalogue.
 */
public record RecipeProfile(
        String id,
        String name,
        @Nullable Integer totalTimeMinutes,
        Set<String> categories,
        List<String> ingredients
) {
    /** Assemble les profils à partir des projections, dans l'ordre de première apparition. */
    public static Map<String, RecipeProfile> assemble(List<RecipeCategoryRow> categoryRows,
                                                      List<RecipeIngredientRow> ingredientRows) {
        Map<String, RecipeCategoryRow> heads = new LinkedHashMap<>();
        Map<String, Set<String>> categories = new LinkedHashMap<>();
        for (RecipeCategoryRow row : categoryRows) {
            heads.putIfAbsent(row.recipeId(), row);
            Set<String> recipeCategories = categories.computeIfAbsent(row.recipeId(), id -> new LinkedHashSet<>());
            if (row.categoryName() != null) {
                recipeCategories.add(row.categoryName());
            }
        }
        Map<String, List<String>> ingredients = new LinkedHashMap<>();
        for (RecipeIngredientRow row : ingredientRows) {
            ingredients.computeIfAbsent(row.recipeId(), id -> new ArrayList<>()).add(row.ingredientName());
        }
        Map<String, RecipeProfile> profiles = new LinkedHashMap<>();
        heads.forEach((id, head) -> profiles.put(id, new RecipeProfile(
                id,
                head.recipeName(),
                head.totalTimeMinutes(),
                Set.copyOf(categories.get(id)),
                List.copyOf(ingredients.getOrDefault(id, List.of())))));
        return profiles;
    }

    /** Vrai si la recette est un plat servable au déjeuner ou au dîner (au moins une catégorie de plat). */
    public boolean isMeal(List<String> mealCategoryPrefixes) {
        if (mealCategoryPrefixes.isEmpty() || categories.isEmpty()) {
            return true;
        }
        return categories.stream().anyMatch(c -> mealCategoryPrefixes.stream().anyMatch(c::startsWith));
    }

    /** Vrai si le nom, une catégorie ou un ingrédient de la recette correspond au terme. */
    public boolean mentions(IngredientMatcher matcher) {
        return matcher.matches(name)
                || categories.stream().anyMatch(matcher::matches)
                || ingredients.stream().anyMatch(matcher::matches);
    }

    public boolean fitsWithin(@Nullable Integer maxTotalMinutes) {
        return maxTotalMinutes == null || totalTimeMinutes == null || totalTimeMinutes <= maxTotalMinutes;
    }
}
