package fr.seblaporte.kitchenvault.ai.planner;

import fr.seblaporte.kitchenvault.entity.Recipe;
import fr.seblaporte.kitchenvault.entity.RecipeListRole;
import org.springframework.lang.Nullable;

/**
 * Recette retenue par le tirage, avec ce qui justifie sa présence.
 *
 * @param recipe          la recette
 * @param role            liste utilisateur à laquelle elle appartient (favoris, à découvrir), sinon null
 * @param semanticMatch   vrai si elle correspond à l'envie exprimée par l'utilisateur
 * @param recentlyPlanned vrai si elle a été réintégrée faute de catalogue suffisant hors rotation
 */
public record RecipeCandidate(
        Recipe recipe,
        @Nullable RecipeListRole role,
        boolean semanticMatch,
        boolean recentlyPlanned
) {
    public String id() {
        return recipe.getId();
    }
}
