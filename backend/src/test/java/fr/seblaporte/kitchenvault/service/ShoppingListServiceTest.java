package fr.seblaporte.kitchenvault.service;

import dev.langchain4j.exception.AuthenticationException;
import fr.seblaporte.kitchenvault.ai.agent.IngredientCategorizationAgent;
import fr.seblaporte.kitchenvault.ai.agent.IngredientCategorizationResult;
import fr.seblaporte.kitchenvault.ai.agent.IngredientCategorizationResult.CategorizedIngredient;
import fr.seblaporte.kitchenvault.ai.error.AiFailure;
import fr.seblaporte.kitchenvault.generated.model.AiErrorCode;
import fr.seblaporte.kitchenvault.service.shopping.IngredientCategoryCache;
import fr.seblaporte.kitchenvault.config.AiProperties;
import fr.seblaporte.kitchenvault.entity.*;
import fr.seblaporte.kitchenvault.repository.RecipeRepository;
import fr.seblaporte.kitchenvault.repository.ShoppingListItemRepository;
import fr.seblaporte.kitchenvault.repository.ShoppingListRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.support.TransactionOperations;

import fr.seblaporte.kitchenvault.entity.Ingredient;
import fr.seblaporte.kitchenvault.entity.IngredientGroup;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ShoppingListServiceTest {

    @Mock ShoppingListRepository shoppingListRepository;
    @Mock ShoppingListItemRepository shoppingListItemRepository;
    @Mock RecipeRepository recipeRepository;
    @Mock IngredientCategorizationAgent categorizationAgent;
    @Mock IngredientCategoryCache categoryCache;
    @Mock AiProperties aiProperties;
    @Mock AiProperties.ShoppingListProperties shoppingListProperties;

    ShoppingListService shoppingListService;

    @BeforeEach
    void setUp() {
        shoppingListService = new ShoppingListService(shoppingListRepository, shoppingListItemRepository,
                recipeRepository, categorizationAgent, categoryCache, aiProperties,
                TransactionOperations.withoutTransaction());
    }

    private void stubAiProperties() {
        when(aiProperties.shoppingList()).thenReturn(shoppingListProperties);
        when(shoppingListProperties.basicNecessities()).thenReturn(List.of("sel", "poivre", "farine"));
    }

    private void stubSelection(ShoppingList list, Recipe... recipes) {
        when(shoppingListRepository.findTopByOrderByCreatedAtAsc()).thenReturn(Optional.of(list));
        for (Recipe recipe : recipes) {
            when(recipeRepository.findById(recipe.getId())).thenReturn(Optional.of(recipe));
        }
        when(shoppingListRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
    }

    // ─── getOrCreateActiveList ────────────────────────────────────────────────

    @Test
    void getOrCreateActiveList_whenNoList_createsAndSavesNewList() {
        when(shoppingListRepository.findTopByOrderByCreatedAtAsc()).thenReturn(Optional.empty());
        when(shoppingListRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        ShoppingList result = shoppingListService.getOrCreateActiveList();

        assertThat(result).isNotNull();
        assertThat(result.getRecipes()).isEmpty();
        assertThat(result.getItems()).isEmpty();
        verify(shoppingListRepository).save(any(ShoppingList.class));
    }

    @Test
    void getOrCreateActiveList_whenListExists_returnsExistingWithoutSaving() {
        ShoppingList existing = new ShoppingList();
        when(shoppingListRepository.findTopByOrderByCreatedAtAsc()).thenReturn(Optional.of(existing));

        ShoppingList result = shoppingListService.getOrCreateActiveList();

        assertThat(result).isSameAs(existing);
        verify(shoppingListRepository, never()).save(any());
    }

    // ─── getShoppingList ──────────────────────────────────────────────────────

    @Test
    void getShoppingList_whenListExists_returnsIt() {
        ShoppingList existing = new ShoppingList();
        when(shoppingListRepository.findTopByOrderByCreatedAtAsc()).thenReturn(Optional.of(existing));

        ShoppingList result = shoppingListService.getShoppingList();

        assertThat(result).isSameAs(existing);
        verify(shoppingListRepository, never()).save(any());
    }

    @Test
    void getShoppingList_whenNoList_returnsEmptyUnsavedList() {
        when(shoppingListRepository.findTopByOrderByCreatedAtAsc()).thenReturn(Optional.empty());

        ShoppingList result = shoppingListService.getShoppingList();

        assertThat(result).isNotNull();
        assertThat(result.getRecipes()).isEmpty();
        assertThat(result.getItems()).isEmpty();
        verify(shoppingListRepository, never()).save(any());
    }

    // ─── addRecipeToSelection ─────────────────────────────────────────────────

    @Test
    void addRecipeToSelection_whenRecipeExists_addsToList() {
        Recipe recipe = makeRecipe("r-1", "Tarte aux pommes");
        ShoppingList list = new ShoppingList();
        when(recipeRepository.findById("r-1")).thenReturn(Optional.of(recipe));
        when(shoppingListRepository.findTopByOrderByCreatedAtAsc()).thenReturn(Optional.of(list));
        when(shoppingListRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        ShoppingListRecipe result = shoppingListService.addRecipeToSelection("r-1");

        assertThat(result.getRecipeNameSnapshot()).isEqualTo("Tarte aux pommes");
        assertThat(result.getRecipeIdSnapshot()).isEqualTo("r-1");
        assertThat(list.getRecipes()).hasSize(1);
        verify(shoppingListRepository).save(list);
    }

    @Test
    void addRecipeToSelection_whenRecipeNotFound_throwsNoSuchElement() {
        when(recipeRepository.findById("unknown")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> shoppingListService.addRecipeToSelection("unknown"))
                .isInstanceOf(NoSuchElementException.class);

        verify(shoppingListRepository, never()).save(any());
    }

    @Test
    void addRecipeToSelection_whenAlreadyInList_isIdempotent() {
        Recipe recipe = makeRecipe("r-1", "Tarte");
        ShoppingList list = new ShoppingList();
        ShoppingListRecipe existing = new ShoppingListRecipe(list, recipe);
        list.getRecipes().add(existing);

        when(recipeRepository.findById("r-1")).thenReturn(Optional.of(recipe));
        when(shoppingListRepository.findTopByOrderByCreatedAtAsc()).thenReturn(Optional.of(list));

        ShoppingListRecipe result = shoppingListService.addRecipeToSelection("r-1");

        assertThat(result).isSameAs(existing);
        assertThat(list.getRecipes()).hasSize(1);
        verify(shoppingListRepository, never()).save(any());
    }

    // ─── removeRecipeFromSelection ────────────────────────────────────────────

    @Test
    void removeRecipeFromSelection_whenInList_removesIt() {
        Recipe recipe = makeRecipe("r-1", "Tarte");
        ShoppingList list = new ShoppingList();
        list.getRecipes().add(new ShoppingListRecipe(list, recipe));
        when(shoppingListRepository.findTopByOrderByCreatedAtAsc()).thenReturn(Optional.of(list));
        when(shoppingListRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        shoppingListService.removeRecipeFromSelection("r-1");

        assertThat(list.getRecipes()).isEmpty();
        verify(shoppingListRepository).save(list);
    }

    @Test
    void removeRecipeFromSelection_whenNoActiveList_doesNothing() {
        when(shoppingListRepository.findTopByOrderByCreatedAtAsc()).thenReturn(Optional.empty());

        shoppingListService.removeRecipeFromSelection("r-1");

        verify(shoppingListRepository, never()).save(any());
    }

    // ─── consolidate ─────────────────────────────────────────────────────────

    @Test
    void consolidate_whenNoRecipes_throwsEmptySelectionException() {
        ShoppingList list = new ShoppingList();
        when(shoppingListRepository.findTopByOrderByCreatedAtAsc()).thenReturn(Optional.of(list));

        assertThatThrownBy(() -> shoppingListService.consolidate())
                .isInstanceOf(ShoppingListService.EmptySelectionException.class);

        verifyNoInteractions(categorizationAgent, categoryCache);
    }

    @Test
    void consolidate_mergesSumsAndFiltersInCode_andAsksTheLlmOnlyForUnknownCategories() {
        stubAiProperties();
        ShoppingList list = new ShoppingList();
        Recipe tarte = recipeWithIngredients("r-1", "Tarte",
                "d'œufs", "3", "de farine", "200 g", "de carottes", "150 g");
        Recipe quiche = recipeWithIngredients("r-2", "Quiche",
                "d'œufs", "2", "du sel", "1 pincée", "de crème", "20 cl");
        list.getRecipes().add(new ShoppingListRecipe(list, tarte));
        list.getRecipes().add(new ShoppingListRecipe(list, quiche));
        stubSelection(list, tarte, quiche);
        // "carotte" is already known: only eggs and cream go to the LLM.
        when(categoryCache.findAll(any())).thenReturn(Map.of("carotte", ShoppingCategory.PRODUCE));
        when(categorizationAgent.categorize(anyString())).thenReturn(new IngredientCategorizationResult(List.of(
                new CategorizedIngredient(1, ShoppingCategory.DAIRY),
                new CategorizedIngredient(2, ShoppingCategory.DAIRY))));

        ShoppingList result = shoppingListService.consolidate();

        assertThat(result.getItems())
                .extracting(ShoppingListItem::getName, ShoppingListItem::getQuantity, ShoppingListItem::getCategory)
                .containsExactly(
                        tuple("Œufs", "5", ShoppingCategory.DAIRY),
                        tuple("Carottes", "150 g", ShoppingCategory.PRODUCE),
                        tuple("Crème", "200 ml", ShoppingCategory.DAIRY));
        ShoppingListItem eggs = result.getItems().iterator().next();
        assertThat(eggs.getSourceRecipeIds()).containsExactly("r-1", "r-2");
        assertThat(eggs.getSourceRecipeNames()).containsEntry("r-1", "Tarte").containsEntry("r-2", "Quiche");
        verify(categorizationAgent).categorize("1. Œufs\n2. Crème\n");
        verify(categoryCache).saveAll(Map.of("oeuf", ShoppingCategory.DAIRY, "creme", ShoppingCategory.DAIRY));
        assertThat(result.getConsolidatedAt()).isNotNull();
        assertThat(result.getRecipes()).allMatch(ShoppingListRecipe::isConsolidated);
    }

    @Test
    void consolidate_whenEveryCategoryIsCached_doesNotCallTheLlm() {
        stubAiProperties();
        ShoppingList list = new ShoppingList();
        Recipe tarte = recipeWithIngredients("r-1", "Tarte", "de carottes", "150 g");
        list.getRecipes().add(new ShoppingListRecipe(list, tarte));
        stubSelection(list, tarte);
        when(categoryCache.findAll(any())).thenReturn(Map.of("carotte", ShoppingCategory.PRODUCE));

        ShoppingList result = shoppingListService.consolidate();

        assertThat(result.getItems()).singleElement().extracting(ShoppingListItem::getCategory)
                .isEqualTo(ShoppingCategory.PRODUCE);
        verifyNoInteractions(categorizationAgent);
    }

    @Test
    void consolidate_ignoresUnknownRefsFromTheLlm_andDefaultsMissingOnesToOther() {
        stubAiProperties();
        ShoppingList list = new ShoppingList();
        Recipe tarte = recipeWithIngredients("r-1", "Tarte", "de carottes", "150 g", "de crème", "20 cl");
        list.getRecipes().add(new ShoppingListRecipe(list, tarte));
        stubSelection(list, tarte);
        when(categoryCache.findAll(any())).thenReturn(Map.of());
        when(categorizationAgent.categorize(anyString())).thenReturn(new IngredientCategorizationResult(List.of(
                new CategorizedIngredient(1, ShoppingCategory.PRODUCE),
                new CategorizedIngredient(7, ShoppingCategory.MEAT),
                new CategorizedIngredient(2, null))));

        ShoppingList result = shoppingListService.consolidate();

        assertThat(result.getItems()).extracting(ShoppingListItem::getCategory)
                .containsExactly(ShoppingCategory.PRODUCE, ShoppingCategory.OTHER);
        verify(categoryCache).saveAll(Map.of("carotte", ShoppingCategory.PRODUCE));
    }

    @Test
    void consolidate_replacesConsolidatedItemsButKeepsCustom() {
        stubAiProperties();
        ShoppingList list = new ShoppingList();
        Recipe recipe = recipeWithIngredients("r-1", "Tarte", "d'œufs", "2");
        list.getRecipes().add(new ShoppingListRecipe(list, recipe));
        ShoppingListItem customItem = new ShoppingListItem(list, "Pain de campagne", null, ShoppingCategory.BAKERY, List.of(), Map.of(), 0);
        customItem.setCustom(true);
        ShoppingListItem oldConsolidated = new ShoppingListItem(list, "Beurre", "100g", ShoppingCategory.DAIRY, List.of("r-1"), Map.of(), 1);
        list.getItems().addAll(List.of(customItem, oldConsolidated));
        stubSelection(list, recipe);
        when(categoryCache.findAll(any())).thenReturn(Map.of("oeuf", ShoppingCategory.DAIRY));

        ShoppingList result = shoppingListService.consolidate();

        assertThat(result.getItems()).hasSize(2);
        assertThat(result.getItems()).anyMatch(i -> i.isCustom() && i.getName().equals("Pain de campagne"));
        assertThat(result.getItems()).anyMatch(i -> !i.isCustom() && i.getName().equals("Œufs"));
    }

    @Test
    void consolidate_whenTheLlmFails_reportsTheCauseAndKeepsTheList() {
        stubAiProperties();
        ShoppingList list = new ShoppingList();
        Recipe recipe = recipeWithIngredients("r-1", "Tarte", "d'œufs", "2");
        list.getRecipes().add(new ShoppingListRecipe(list, recipe));
        when(shoppingListRepository.findTopByOrderByCreatedAtAsc()).thenReturn(Optional.of(list));
        when(recipeRepository.findById("r-1")).thenReturn(Optional.of(recipe));
        when(categoryCache.findAll(any())).thenReturn(Map.of());
        when(categorizationAgent.categorize(anyString()))
                .thenThrow(new AuthenticationException("Forbidden: authentication failed."));

        assertThatThrownBy(() -> shoppingListService.consolidate())
                .isInstanceOfSatisfying(AiFailure.AiServiceException.class,
                        e -> assertThat(e.code()).isEqualTo(AiErrorCode.AI_AUTHENTICATION_FAILED));
        verify(shoppingListRepository, never()).save(any());
    }

    @Test
    void consolidate_whenRecipeDeletedFromRepo_continuesWithoutIngredients() {
        stubAiProperties();
        ShoppingList list = new ShoppingList();
        Recipe recipe = makeRecipe("r-deleted", "Recette supprimée");
        list.getRecipes().add(new ShoppingListRecipe(list, recipe));
        when(shoppingListRepository.findTopByOrderByCreatedAtAsc()).thenReturn(Optional.of(list));
        when(recipeRepository.findById("r-deleted")).thenReturn(Optional.empty());
        when(categoryCache.findAll(any())).thenReturn(Map.of());
        when(shoppingListRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        ShoppingList result = shoppingListService.consolidate();

        assertThat(result.getItems()).isEmpty();
        verifyNoInteractions(categorizationAgent);
    }

    // ─── addCustomItem ────────────────────────────────────────────────────────

    @Test
    void addCustomItem_setsCustomFlagAndCategory() {
        ShoppingList list = new ShoppingList();
        when(shoppingListRepository.findTopByOrderByCreatedAtAsc()).thenReturn(Optional.of(list));
        when(shoppingListRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        ShoppingListItem result = shoppingListService.addCustomItem("Pain bio", "1 baguette");

        assertThat(result.isCustom()).isTrue();
        assertThat(result.getName()).isEqualTo("Pain bio");
        assertThat(result.getQuantity()).isEqualTo("1 baguette");
        assertThat(result.getCategory()).isEqualTo(ShoppingCategory.OTHER);
    }

    @Test
    void addCustomItem_sortOrderFollowsExistingItems() {
        ShoppingList list = new ShoppingList();
        ShoppingListItem existing = new ShoppingListItem(list, "Oeufs", "6", ShoppingCategory.DAIRY, List.of(), Map.of(), 5);
        list.getItems().add(existing);
        when(shoppingListRepository.findTopByOrderByCreatedAtAsc()).thenReturn(Optional.of(list));
        when(shoppingListRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        ShoppingListItem result = shoppingListService.addCustomItem("Lait", "1L");

        assertThat(result.getSortOrder()).isEqualTo(6);
    }

    // ─── toggleItem ───────────────────────────────────────────────────────────

    @Test
    void toggleItem_whenNotChecked_setsCheckedTrue() {
        ShoppingList list = new ShoppingList();
        UUID itemId = UUID.randomUUID();
        ShoppingListItem item = new ShoppingListItem(list, "Carottes", "500g", ShoppingCategory.PRODUCE, List.of(), Map.of(), 0);
        when(shoppingListItemRepository.findById(itemId)).thenReturn(Optional.of(item));
        when(shoppingListItemRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        ShoppingListItem result = shoppingListService.toggleItem(itemId);

        assertThat(result.isChecked()).isTrue();
    }

    @Test
    void toggleItem_whenChecked_setsCheckedFalse() {
        ShoppingList list = new ShoppingList();
        UUID itemId = UUID.randomUUID();
        ShoppingListItem item = new ShoppingListItem(list, "Carottes", "500g", ShoppingCategory.PRODUCE, List.of(), Map.of(), 0);
        item.setChecked(true);
        when(shoppingListItemRepository.findById(itemId)).thenReturn(Optional.of(item));
        when(shoppingListItemRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        ShoppingListItem result = shoppingListService.toggleItem(itemId);

        assertThat(result.isChecked()).isFalse();
    }

    @Test
    void toggleItem_whenItemNotFound_throwsNoSuchElement() {
        UUID itemId = UUID.randomUUID();
        when(shoppingListItemRepository.findById(itemId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> shoppingListService.toggleItem(itemId))
                .isInstanceOf(NoSuchElementException.class);
    }

    // ─── deleteItem ───────────────────────────────────────────────────────────

    @Test
    void deleteItem_delegatesToRepository() {
        UUID itemId = UUID.randomUUID();

        shoppingListService.deleteItem(itemId);

        verify(shoppingListItemRepository).deleteById(itemId);
    }

    // ─── clearList ────────────────────────────────────────────────────────────

    @Test
    void clearList_removesAllRecipesAndItemsAndResetsDates() {
        ShoppingList list = new ShoppingList();
        Recipe recipe = makeRecipe("r-1", "Tarte");
        list.getRecipes().add(new ShoppingListRecipe(list, recipe));
        ShoppingListItem item = new ShoppingListItem(list, "Oeufs", "3", ShoppingCategory.DAIRY, List.of(), Map.of(), 0);
        list.getItems().add(item);
        list.setConsolidatedAt(Instant.now());

        when(shoppingListRepository.findTopByOrderByCreatedAtAsc()).thenReturn(Optional.of(list));
        when(shoppingListRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        shoppingListService.clearList();

        assertThat(list.getRecipes()).isEmpty();
        assertThat(list.getItems()).isEmpty();
        assertThat(list.getConsolidatedAt()).isNull();
        verify(shoppingListRepository).save(list);
    }

    @Test
    void clearList_whenNoActiveList_doesNothing() {
        when(shoppingListRepository.findTopByOrderByCreatedAtAsc()).thenReturn(Optional.empty());

        shoppingListService.clearList();

        verify(shoppingListRepository, never()).save(any());
    }

    // ─── ShoppingListItem constructor defaults ────────────────────────────────

    @Test
    void shoppingListItemConstructor_whenNullCollections_usesEmptyDefaults() {
        ShoppingList list = new ShoppingList();
        ShoppingListItem item = new ShoppingListItem(list, "Test", null, ShoppingCategory.OTHER, null, null, 0);

        assertThat(item.getSourceRecipeIds()).isEmpty();
        assertThat(item.getSourceRecipeNames()).isEmpty();
    }

    // ─── helpers ─────────────────────────────────────────────────────────────

    private Recipe makeRecipe(String id, String name) {
        Recipe recipe = new Recipe(id);
        recipe.setName(name);
        return recipe;
    }

    /** Ingredients as name/description pairs, as synced from Cookidoo ("de carottes", "150 g"). */
    private Recipe recipeWithIngredients(String id, String name, String... nameAndDescription) {
        Recipe recipe = new Recipe(id);
        recipe.setName(name);
        IngredientGroup group = new IngredientGroup(recipe, null, 0);
        for (int i = 0; i < nameAndDescription.length; i += 2) {
            group.getIngredients().add(new Ingredient(id + "-i" + i, group, nameAndDescription[i], nameAndDescription[i + 1], i));
        }
        recipe.getIngredientGroups().add(group);
        return recipe;
    }
}
