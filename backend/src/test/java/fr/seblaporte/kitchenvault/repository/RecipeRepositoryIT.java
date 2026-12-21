package fr.seblaporte.kitchenvault.repository;

import fr.seblaporte.kitchenvault.entity.Category;
import fr.seblaporte.kitchenvault.entity.Ingredient;
import fr.seblaporte.kitchenvault.entity.IngredientGroup;
import fr.seblaporte.kitchenvault.entity.Recipe;
import org.assertj.db.type.Table;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.junit.jupiter.Testcontainers;

import javax.sql.DataSource;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@Testcontainers
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class RecipeRepositoryIT {

    @Autowired RecipeRepository recipeRepository;
    @Autowired CategoryRepository categoryRepository;
    @Autowired DataSource dataSource;

    @BeforeEach
    void cleanUp() {
        recipeRepository.deleteAll();
        categoryRepository.deleteAll();
    }

    @Test
    void save_persistsRowInDatabase() {
        recipeRepository.save(makeRecipe("r-1", "Tarte aux pommes"));

        org.assertj.db.api.Assertions.assertThat(new Table(dataSource, "recipe"))
                .hasNumberOfRows(1)
                .row(0)
                    .value("id").isEqualTo("r-1")
                    .value("name").isEqualTo("Tarte aux pommes");
    }

    @Test
    void findRecipeCategoryRows_returnsOneRowPerCategory_andNullForUncategorizedRecipes() {
        Category soups = categoryRepository.save(new Category("c-soup", "Soupes"));
        Category mains = categoryRepository.save(new Category("c-main", "Plat principal - Viandes"));
        Recipe soup = makeRecipe("r-1", "Soupe chinoise au bœuf");
        soup.setTotalTimeMinutes(30);
        soup.getCategories().addAll(List.of(soups, mains));
        recipeRepository.save(soup);
        recipeRepository.save(makeRecipe("r-2", "Sans catégorie"));

        List<RecipeCategoryRow> rows = recipeRepository.findRecipeCategoryRows();

        assertThat(rows).containsExactlyInAnyOrder(
                new RecipeCategoryRow("r-1", "Soupe chinoise au bœuf", 30, "Soupes"),
                new RecipeCategoryRow("r-1", "Soupe chinoise au bœuf", 30, "Plat principal - Viandes"),
                new RecipeCategoryRow("r-2", "Sans catégorie", null, null));
    }

    @Test
    void findRecipeIngredientRows_returnsEveryIngredientWithItsRecipe() {
        Recipe recipe = makeRecipe("r-1", "Poireaux vinaigrette");
        IngredientGroup group = new IngredientGroup(recipe, "Principal", 0);
        group.getIngredients().add(new Ingredient("i-1", group, "de poireaux", null, 0));
        group.getIngredients().add(new Ingredient("i-2", group, "de moutarde", null, 1));
        recipe.getIngredientGroups().add(group);
        recipeRepository.save(recipe);

        assertThat(recipeRepository.findRecipeIngredientRows()).containsExactlyInAnyOrder(
                new RecipeIngredientRow("r-1", "de poireaux"),
                new RecipeIngredientRow("r-1", "de moutarde"));
    }

    @Test
    void findByNameContainingIgnoreCase_matchesCaseInsensitive() {
        recipeRepository.save(makeRecipe("r-1", "Tarte aux pommes"));
        recipeRepository.save(makeRecipe("r-2", "Soupe de légumes"));
        recipeRepository.save(makeRecipe("r-3", "TARTE au citron"));

        org.assertj.db.api.Assertions.assertThat(new Table(dataSource, "recipe"))
                .hasNumberOfRows(3);

        Page<Recipe> result = recipeRepository.findByNameContainingIgnoreCase("tarte", PageRequest.of(0, 10));

        assertThat(result.getContent()).hasSize(2);
        assertThat(result.getContent()).extracting(Recipe::getId)
                .containsExactlyInAnyOrder("r-1", "r-3");
    }

    @Test
    void findOutdatedRecipes_returnsOnlyStaleRecipes() {
        Recipe fresh = makeRecipe("r-fresh", "Recette fraîche");
        fresh.setLastSyncedAt(Instant.now());
        Recipe stale = makeRecipe("r-stale", "Vieille recette");
        stale.setLastSyncedAt(Instant.now().minus(48, ChronoUnit.HOURS));

        recipeRepository.save(fresh);
        recipeRepository.save(stale);

        org.assertj.db.api.Assertions.assertThat(new Table(dataSource, "recipe"))
                .hasNumberOfRows(2);

        Instant threshold = Instant.now().minus(24, ChronoUnit.HOURS);
        List<Recipe> outdated = recipeRepository.findOutdatedRecipes(threshold);

        assertThat(outdated).hasSize(1);
        assertThat(outdated.get(0).getId()).isEqualTo("r-stale");
    }

    @Test
    void save_sameId_updatesExistingRow() {
        recipeRepository.save(makeRecipe("r-1", "Ancien nom"));
        Recipe updated = makeRecipe("r-1", "Nouveau nom");
        recipeRepository.save(updated);

        org.assertj.db.api.Assertions.assertThat(new Table(dataSource, "recipe"))
                .hasNumberOfRows(1)
                .column("name")
                    .hasValues("Nouveau nom");
    }

    private Recipe makeRecipe(String id, String name) {
        Recipe recipe = new Recipe(id);
        recipe.setName(name);
        recipe.setLastSyncedAt(Instant.now());
        return recipe;
    }
}
