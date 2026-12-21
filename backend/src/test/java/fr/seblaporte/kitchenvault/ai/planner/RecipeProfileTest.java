package fr.seblaporte.kitchenvault.ai.planner;

import fr.seblaporte.kitchenvault.repository.RecipeCategoryRow;
import fr.seblaporte.kitchenvault.repository.RecipeIngredientRow;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class RecipeProfileTest {

    private static final List<String> MEALS = List.of("Plat principal", "Soupes");

    @Test
    void assemble_groupsCategoriesAndIngredientsPerRecipe() {
        Map<String, RecipeProfile> profiles = RecipeProfile.assemble(
                List.of(
                        new RecipeCategoryRow("r1", "Soupe chinoise", 30, "Soupes"),
                        new RecipeCategoryRow("r1", "Soupe chinoise", 30, "Plat principal - Viandes"),
                        new RecipeCategoryRow("r2", "Sans catégorie", null, null)),
                List.of(
                        new RecipeIngredientRow("r1", "de bœuf"),
                        new RecipeIngredientRow("r1", "de nouilles")));

        assertThat(profiles).containsOnlyKeys("r1", "r2");
        assertThat(profiles.get("r1").categories()).containsExactlyInAnyOrder("Soupes", "Plat principal - Viandes");
        assertThat(profiles.get("r1").ingredients()).containsExactly("de bœuf", "de nouilles");
        assertThat(profiles.get("r2").categories()).isEmpty();
        assertThat(profiles.get("r2").ingredients()).isEmpty();
    }

    @Test
    void isMeal_requiresAtLeastOneMealCategory() {
        assertThat(profile(Set.of("Pâtisserie, gâteaux et tartes")).isMeal(MEALS)).isFalse();
        assertThat(profile(Set.of("Pâtisserie, gâteaux et tartes", "Soupes")).isMeal(MEALS)).isTrue();
        assertThat(profile(Set.of("Plat principal - Poissons et fruits de mer")).isMeal(MEALS)).isTrue();
    }

    @Test
    void isMeal_acceptsEverything_whenNoCategoryOrNoFilter() {
        assertThat(profile(Set.of()).isMeal(MEALS)).isTrue();
        assertThat(profile(Set.of("Pâtisserie, gâteaux et tartes")).isMeal(List.of())).isTrue();
    }

    @Test
    void fitsWithin_treatsUnknownTimeAsCompatible() {
        RecipeProfile timed = new RecipeProfile("r", "R", 45, Set.of(), List.of());
        RecipeProfile untimed = new RecipeProfile("r", "R", null, Set.of(), List.of());

        assertThat(timed.fitsWithin(null)).isTrue();
        assertThat(timed.fitsWithin(45)).isTrue();
        assertThat(timed.fitsWithin(30)).isFalse();
        assertThat(untimed.fitsWithin(30)).isTrue();
    }

    private static RecipeProfile profile(Set<String> categories) {
        return new RecipeProfile("r", "R", 30, categories, List.of());
    }
}
