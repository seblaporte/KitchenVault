package fr.seblaporte.kitchenvault.ai.planner;

import fr.seblaporte.kitchenvault.entity.Category;
import fr.seblaporte.kitchenvault.entity.Ingredient;
import fr.seblaporte.kitchenvault.entity.Recipe;
import fr.seblaporte.kitchenvault.entity.RecipeListRole;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Rend les candidates sous forme de lignes compactes pour le prompt du planificateur : juste
 * ce qu'il faut au LLM pour composer une semaine équilibrée (temps, type de plat, ingrédients
 * principaux) sans saturer son contexte.
 */
public final class RecipeCandidateFormatter {

    static final int MAX_INGREDIENTS = 8;

    private RecipeCandidateFormatter() {}

    public static String format(List<RecipeCandidate> candidates) {
        if (candidates.isEmpty()) {
            return "(aucune recette disponible)\n";
        }
        return candidates.stream()
                .map(RecipeCandidateFormatter::formatLine)
                .collect(Collectors.joining("\n", "", "\n"));
    }

    static String formatLine(RecipeCandidate candidate) {
        Recipe recipe = candidate.recipe();
        List<String> parts = new ArrayList<>();
        parts.add("id: " + recipe.getId());
        parts.add(recipe.getName());
        if (recipe.getTotalTimeMinutes() != null && recipe.getTotalTimeMinutes() > 0) {
            parts.add(recipe.getTotalTimeMinutes() + " min");
        }
        if (recipe.getDifficulty() != null && !recipe.getDifficulty().isBlank()) {
            parts.add(recipe.getDifficulty());
        }
        String categories = recipe.getCategories().stream()
                .map(Category::getName)
                .sorted()
                .collect(Collectors.joining(", "));
        if (!categories.isBlank()) {
            parts.add("catégories : " + categories);
        }
        String ingredients = recipe.getIngredientGroups().stream()
                .flatMap(g -> g.getIngredients().stream())
                .map(Ingredient::getName)
                .distinct()
                .limit(MAX_INGREDIENTS)
                .collect(Collectors.joining(", "));
        if (!ingredients.isBlank()) {
            parts.add("ingrédients : " + ingredients);
        }
        List<String> tags = tags(candidate);
        if (!tags.isEmpty()) {
            parts.add(String.join(", ", tags));
        }
        return "- " + String.join(" | ", parts);
    }

    private static List<String> tags(RecipeCandidate candidate) {
        List<String> tags = new ArrayList<>();
        if (candidate.role() == RecipeListRole.FAVORITES) {
            tags.add("[favorite]");
        } else if (candidate.role() == RecipeListRole.DISCOVERY) {
            tags.add("[à découvrir]");
        }
        if (!candidate.seasonalIngredients().isEmpty()) {
            tags.add("[de saison : " + String.join(", ", candidate.seasonalIngredients()).toLowerCase() + "]");
        }
        if (candidate.semanticMatch()) {
            tags.add("[correspond à l'envie]");
        }
        if (candidate.recentlyPlanned()) {
            tags.add("[déjà cuisinée récemment]");
        }
        return tags;
    }
}
