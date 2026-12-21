package fr.seblaporte.kitchenvault.ai.planner;

import fr.seblaporte.kitchenvault.entity.Category;
import fr.seblaporte.kitchenvault.entity.Ingredient;
import fr.seblaporte.kitchenvault.entity.IngredientGroup;
import fr.seblaporte.kitchenvault.entity.Recipe;
import fr.seblaporte.kitchenvault.entity.RecipeListRole;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

class RecipeCandidateFormatterTest {

    @Test
    void formatLine_containsIdNameTimeDifficultyCategoriesAndIngredients() {
        Recipe recipe = recipe("r1", "Curry de lentilles", 35, "facile", List.of("lentilles", "lait de coco", "curry"));
        recipe.getCategories().add(new Category("c1", "Plat principal"));

        String line = RecipeCandidateFormatter.formatLine(new RecipeCandidate(recipe, null, false, false));

        assertThat(line).isEqualTo("- id: r1 | Curry de lentilles | 35 min | facile | catégories : Plat principal"
                + " | ingrédients : lentilles, lait de coco, curry");
    }

    @Test
    void formatLine_tagsRoleSemanticMatchAndRecentlyPlanned() {
        Recipe recipe = recipe("r1", "Gratin", null, null, List.of());

        assertThat(RecipeCandidateFormatter.formatLine(new RecipeCandidate(recipe, RecipeListRole.FAVORITES, true, true)))
                .isEqualTo("- id: r1 | Gratin | [favorite], [correspond à l'envie], [déjà cuisinée récemment]");
        assertThat(RecipeCandidateFormatter.formatLine(new RecipeCandidate(recipe, RecipeListRole.DISCOVERY, false, false)))
                .isEqualTo("- id: r1 | Gratin | [à découvrir]");
    }

    @Test
    void formatLine_limitsAndDeduplicatesIngredients() {
        List<String> ingredients = IntStream.range(0, 12).mapToObj(i -> "ing" + (i % 10)).toList();
        Recipe recipe = recipe("r1", "Salade composée", 10, null, ingredients);

        String line = RecipeCandidateFormatter.formatLine(new RecipeCandidate(recipe, null, false, false));

        assertThat(line).endsWith("ingrédients : ing0, ing1, ing2, ing3, ing4, ing5, ing6, ing7");
    }

    @Test
    void format_emptyList_saysNoRecipeAvailable() {
        assertThat(RecipeCandidateFormatter.format(List.of())).contains("aucune recette disponible");
    }

    @Test
    void format_oneLinePerCandidate() {
        String text = RecipeCandidateFormatter.format(List.of(
                new RecipeCandidate(recipe("a", "A", null, null, List.of()), null, false, false),
                new RecipeCandidate(recipe("b", "B", null, null, List.of()), null, false, false)));

        assertThat(text).isEqualTo("- id: a | A\n- id: b | B\n");
    }

    static Recipe recipe(String id, String name, Integer totalTime, String difficulty, List<String> ingredientNames) {
        Recipe recipe = new Recipe(id);
        recipe.setName(name);
        recipe.setTotalTimeMinutes(totalTime);
        recipe.setDifficulty(difficulty);
        IngredientGroup group = new IngredientGroup(recipe, "Principal", 0);
        for (int i = 0; i < ingredientNames.size(); i++) {
            group.getIngredients().add(new Ingredient("i" + i, group, ingredientNames.get(i), null, i));
        }
        recipe.getIngredientGroups().add(group);
        return recipe;
    }
}
