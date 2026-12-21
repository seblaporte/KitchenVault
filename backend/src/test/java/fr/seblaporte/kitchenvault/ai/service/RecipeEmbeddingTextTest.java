package fr.seblaporte.kitchenvault.ai.service;

import fr.seblaporte.kitchenvault.entity.Category;
import fr.seblaporte.kitchenvault.entity.Ingredient;
import fr.seblaporte.kitchenvault.entity.IngredientGroup;
import fr.seblaporte.kitchenvault.entity.Nutrition;
import fr.seblaporte.kitchenvault.entity.NutritionGroup;
import fr.seblaporte.kitchenvault.entity.Recipe;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

class RecipeEmbeddingTextTest {

    @Test
    void of_describesTheRecipeInPlainFrench() {
        Recipe recipe = recipe("r-123", "Gratin de poireaux");
        recipe.setTotalTimeMinutes(45);
        recipe.setDifficulty("Facile");
        recipe.getCategories().add(new Category("c1", "Plat principal - Végétarien"));
        ingredients(recipe, "de poireaux", "de crème liquide", "d'emmental râpé");
        nutrition(recipe, "portion", 1, "kcal", 350, "protein", 12, "dietaryFibre", 9);

        assertThat(RecipeEmbeddingText.of(recipe)).isEqualTo(
                "Gratin de poireaux. Type de plat : Plat principal - Végétarien. "
                        + "Ingrédients : poireaux, crème liquide, emmental râpé. "
                        + "Prêt en 45 min, difficulté facile. Plat léger, riche en fibres.");
    }

    @Test
    void of_neverContainsTheTechnicalIdNorRawNutritionNumbers() {
        Recipe recipe = recipe("r-123", "Bœuf bourguignon");
        nutrition(recipe, "portion", 1, "kcal", 812, "protein", 48, "sodium", 900);

        String text = RecipeEmbeddingText.of(recipe);

        assertThat(text).doesNotContain("r-123").doesNotContain("812").doesNotContain("kcal").doesNotContain("sodium");
        assertThat(text).contains("Plat copieux, riche en protéines");
    }

    @Test
    void of_minimalRecipe_isJustItsName() {
        assertThat(RecipeEmbeddingText.of(recipe("r1", "Tarte aux pommes"))).isEqualTo("Tarte aux pommes.");
    }

    @Test
    void of_limitsAndDeduplicatesIngredients() {
        Recipe recipe = recipe("r1", "Salade");
        ingredients(recipe, IntStream.range(0, 30).mapToObj(i -> "de ingrédient " + (i % 20)).toArray(String[]::new));

        String text = RecipeEmbeddingText.of(recipe);

        assertThat(text).contains("ingrédient 14").doesNotContain("ingrédient 15");
    }

    @Test
    void nutritionProfile_ignoresGroupsThatAreNotPerPortion() {
        Recipe recipe = recipe("r1", "Pain");
        nutrition(recipe, "100 g", 1, "kcal", 250);

        assertThat(RecipeEmbeddingText.nutritionProfile(recipe)).isEmpty();
    }

    @Test
    void nutritionProfile_averageMealHasNoLabel() {
        Recipe recipe = recipe("r1", "Plat");
        nutrition(recipe, "portion", 1, "kcal", 550, "protein", 20, "dietaryFibre", 4);

        assertThat(RecipeEmbeddingText.nutritionProfile(recipe)).isEmpty();
    }

    @ParameterizedTest(name = "\"{0}\" → \"{1}\"")
    @CsvSource(delimiter = '|', value = {
            "de poireaux                      | poireaux",
            "d'épinards frais                 | épinards frais",
            "d’huile d'olive                  | huile d'olive",
            "du lait                          | lait",
            "des œufs                         | œufs",
            "de la crème                      | crème",
            "de l'ail                         | ail",
            "de brocoli, détaillé en bouquets | brocoli",
            "tomates                          | tomates",
            "dés de jambon                    | dés de jambon",
    })
    void cleanIngredient(String raw, String expected) {
        assertThat(RecipeEmbeddingText.cleanIngredient(raw)).isEqualTo(expected);
    }

    private static Recipe recipe(String id, String name) {
        Recipe recipe = new Recipe(id);
        recipe.setName(name);
        return recipe;
    }

    private static void ingredients(Recipe recipe, String... names) {
        IngredientGroup group = new IngredientGroup(recipe, "Principal", 0);
        for (int i = 0; i < names.length; i++) {
            group.getIngredients().add(new Ingredient("i" + i, group, names[i], null, i));
        }
        recipe.getIngredientGroups().add(group);
    }

    /** {@code values} alterne type et valeur : "kcal", 350, "protein", 12… */
    private static void nutrition(Recipe recipe, String unitNotation, int quantity, Object... values) {
        NutritionGroup group = new NutritionGroup(recipe, null, quantity, unitNotation);
        for (int i = 0; i < values.length; i += 2) {
            group.getNutritions().add(new Nutrition(group, (String) values[i],
                    BigDecimal.valueOf(((Number) values[i + 1]).doubleValue()), "x"));
        }
        recipe.getNutritionGroups().add(group);
    }
}
