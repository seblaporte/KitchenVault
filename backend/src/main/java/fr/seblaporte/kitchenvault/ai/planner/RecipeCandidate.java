package fr.seblaporte.kitchenvault.ai.planner;

import fr.seblaporte.kitchenvault.entity.Recipe;
import fr.seblaporte.kitchenvault.entity.RecipeListRole;
import org.springframework.lang.Nullable;

import java.util.List;

/**
 * Recette retenue par le tirage, avec ce qui justifie sa présence.
 *
 * @param recipe          la recette
 * @param role            liste utilisateur à laquelle elle appartient (favoris, à découvrir), sinon null
 * @param semanticMatch   vrai si elle correspond à l'envie exprimée par l'utilisateur
 * @param recentlyPlanned vrai si elle a été réintégrée faute de catalogue suffisant hors rotation
 * @param seasonalIngredients légumes de saison qu'elle contient (vide sinon)
 */
public record RecipeCandidate(
        Recipe recipe,
        @Nullable RecipeListRole role,
        boolean semanticMatch,
        boolean recentlyPlanned,
        List<String> seasonalIngredients
) {
    public RecipeCandidate {
        seasonalIngredients = seasonalIngredients == null ? List.of() : List.copyOf(seasonalIngredients);
    }

    public RecipeCandidate(Recipe recipe, @Nullable RecipeListRole role, boolean semanticMatch, boolean recentlyPlanned) {
        this(recipe, role, semanticMatch, recentlyPlanned, List.of());
    }

    public String id() {
        return recipe.getId();
    }
}
