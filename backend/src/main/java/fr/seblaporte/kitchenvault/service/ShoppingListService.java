package fr.seblaporte.kitchenvault.service;

import fr.seblaporte.kitchenvault.ai.agent.IngredientCategorizationAgent;
import fr.seblaporte.kitchenvault.ai.agent.IngredientCategorizationResult;
import fr.seblaporte.kitchenvault.ai.error.AiFailure;
import fr.seblaporte.kitchenvault.config.AiProperties;
import fr.seblaporte.kitchenvault.entity.*;
import fr.seblaporte.kitchenvault.repository.RecipeRepository;
import fr.seblaporte.kitchenvault.repository.ShoppingListItemRepository;
import fr.seblaporte.kitchenvault.repository.ShoppingListRepository;
import fr.seblaporte.kitchenvault.service.shopping.IngredientCategoryCache;
import fr.seblaporte.kitchenvault.service.shopping.IngredientConsolidator;
import fr.seblaporte.kitchenvault.service.shopping.IngredientConsolidator.ConsolidatedLine;
import fr.seblaporte.kitchenvault.service.shopping.IngredientConsolidator.SourceIngredient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionOperations;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.UUID;

@Service
public class ShoppingListService {

    private static final Logger log = LoggerFactory.getLogger(ShoppingListService.class);

    private final ShoppingListRepository shoppingListRepository;
    private final ShoppingListItemRepository shoppingListItemRepository;
    private final RecipeRepository recipeRepository;
    private final IngredientCategorizationAgent categorizationAgent;
    private final IngredientCategoryCache categoryCache;
    private final AiProperties aiProperties;
    private final TransactionOperations transactions;

    public ShoppingListService(ShoppingListRepository shoppingListRepository,
                               ShoppingListItemRepository shoppingListItemRepository,
                               RecipeRepository recipeRepository,
                               IngredientCategorizationAgent categorizationAgent,
                               IngredientCategoryCache categoryCache,
                               AiProperties aiProperties,
                               TransactionOperations transactions) {
        this.shoppingListRepository = shoppingListRepository;
        this.shoppingListItemRepository = shoppingListItemRepository;
        this.recipeRepository = recipeRepository;
        this.categorizationAgent = categorizationAgent;
        this.categoryCache = categoryCache;
        this.aiProperties = aiProperties;
        this.transactions = transactions;
    }

    @Transactional
    public ShoppingList getOrCreateActiveList() {
        return shoppingListRepository.findTopByOrderByCreatedAtAsc()
                .orElseGet(() -> shoppingListRepository.save(new ShoppingList()));
    }

    @Transactional(readOnly = true)
    public ShoppingList getShoppingList() {
        return shoppingListRepository.findTopByOrderByCreatedAtAsc()
                .orElseGet(() -> {
                    ShoppingList empty = new ShoppingList();
                    // Return unsaved empty list so caller gets an empty response without DB write
                    return empty;
                });
    }

    @Transactional
    public ShoppingListRecipe addRecipeToSelection(String recipeId) {
        Recipe recipe = recipeRepository.findById(recipeId)
                .orElseThrow(() -> new NoSuchElementException("Recipe not found: " + recipeId));

        ShoppingList list = getOrCreateActiveList();

        // Idempotent: skip if recipe already in selection
        boolean alreadyAdded = list.getRecipes().stream()
                .anyMatch(r -> recipeId.equals(r.getRecipeIdSnapshot()));
        if (alreadyAdded) {
            return list.getRecipes().stream()
                    .filter(r -> recipeId.equals(r.getRecipeIdSnapshot()))
                    .findFirst()
                    .orElseThrow();
        }

        ShoppingListRecipe selection = new ShoppingListRecipe(list, recipe);
        list.getRecipes().add(selection);
        list.setUpdatedAt(Instant.now());
        shoppingListRepository.save(list);

        return selection;
    }

    @Transactional
    public void removeRecipeFromSelection(String recipeId) {
        shoppingListRepository.findTopByOrderByCreatedAtAsc().ifPresent(list -> {
            list.getRecipes().removeIf(r -> recipeId.equals(r.getRecipeIdSnapshot()));
            list.setUpdatedAt(Instant.now());
            shoppingListRepository.save(list);
        });
    }

    /**
     * Consolide la sélection en code (produits de base exclus, ingrédients de même nom fusionnés,
     * quantités de même unité additionnées) puis range chaque article par rayon : cache d'abord,
     * LLM seulement pour les ingrédients encore inconnus, appelé hors transaction.
     */
    public ShoppingList consolidate() {
        List<SourceIngredient> ingredients = transactions.execute(status -> readSelectedIngredients());
        List<ConsolidatedLine> lines = new IngredientConsolidator(aiProperties.shoppingList().basicNecessities())
                .consolidate(ingredients);
        log.info("Consolidating shopping list: {} ingredients → {} items", ingredients.size(), lines.size());
        Map<String, ShoppingCategory> categories = categorize(lines);
        return transactions.execute(status -> saveConsolidation(lines, categories));
    }

    private List<SourceIngredient> readSelectedIngredients() {
        ShoppingList list = getOrCreateActiveList();
        if (list.getRecipes().isEmpty()) {
            throw new EmptySelectionException("Aucune recette dans la sélection. Ajoutez des recettes avant de consolider.");
        }
        List<SourceIngredient> ingredients = new ArrayList<>();
        for (ShoppingListRecipe selection : list.getRecipes()) {
            String recipeId = selection.getRecipeIdSnapshot();
            recipeRepository.findById(recipeId).ifPresentOrElse(
                    recipe -> recipe.getIngredientGroups().forEach(group -> group.getIngredients().forEach(ingredient ->
                            ingredients.add(new SourceIngredient(recipeId, ingredient.getName(), ingredient.getDescription())))),
                    () -> log.warn("Recipe {} not found when consolidating the shopping list", recipeId));
        }
        return ingredients;
    }

    /** Rayon de chaque ligne, par clé : cache, puis LLM pour les clés inconnues (résultat mis en cache). */
    Map<String, ShoppingCategory> categorize(List<ConsolidatedLine> lines) {
        Map<String, ShoppingCategory> categories = new HashMap<>(
                categoryCache.findAll(lines.stream().map(ConsolidatedLine::key).toList()));
        List<ConsolidatedLine> unknown = lines.stream().filter(l -> !categories.containsKey(l.key())).toList();
        if (unknown.isEmpty()) {
            return categories;
        }

        StringBuilder request = new StringBuilder();
        for (int i = 0; i < unknown.size(); i++) {
            request.append(i + 1).append(". ").append(unknown.get(i).name()).append("\n");
        }
        IngredientCategorizationResult result;
        try {
            result = categorizationAgent.categorize(request.toString());
        } catch (RuntimeException e) {
            log.error("Ingredient categorization failed: {}", e.getMessage());
            throw AiFailure.wrap(e);
        }

        Map<String, ShoppingCategory> learned = new HashMap<>();
        if (result != null && result.items() != null) {
            for (IngredientCategorizationResult.CategorizedIngredient item : result.items()) {
                // Only refs we sent are trusted; an unknown or missing one stays uncategorized (OTHER).
                if (item != null && item.category() != null && item.ref() >= 1 && item.ref() <= unknown.size()) {
                    learned.putIfAbsent(unknown.get(item.ref() - 1).key(), item.category());
                }
            }
        }
        if (learned.size() < unknown.size()) {
            log.warn("LLM categorized {} of {} new ingredients; the others default to OTHER", learned.size(), unknown.size());
        }
        categoryCache.saveAll(learned);
        categories.putAll(learned);
        return categories;
    }

    private ShoppingList saveConsolidation(List<ConsolidatedLine> lines, Map<String, ShoppingCategory> categories) {
        ShoppingList list = getOrCreateActiveList();
        Map<String, String> recipeNames = new HashMap<>();
        list.getRecipes().forEach(r -> recipeNames.put(r.getRecipeIdSnapshot(), r.getRecipeNameSnapshot()));

        // Remove previously consolidated (non-custom) items, keep custom items
        list.getItems().removeIf(item -> !item.isCustom());

        int sortOrder = 0;
        for (ConsolidatedLine line : lines) {
            Map<String, String> sourceNames = new HashMap<>();
            line.sourceRecipeIds().stream().filter(recipeNames::containsKey)
                    .forEach(id -> sourceNames.put(id, recipeNames.get(id)));
            list.getItems().add(new ShoppingListItem(
                    list,
                    line.name(),
                    line.quantity(),
                    categories.getOrDefault(line.key(), ShoppingCategory.OTHER),
                    line.sourceRecipeIds(),
                    sourceNames,
                    sortOrder++));
        }

        list.getRecipes().forEach(r -> r.setConsolidated(true));
        list.setConsolidatedAt(Instant.now());
        list.setUpdatedAt(Instant.now());
        return shoppingListRepository.save(list);
    }

    @Transactional
    public ShoppingListItem addCustomItem(String name, String quantity) {
        ShoppingList list = getOrCreateActiveList();

        int nextOrder = list.getItems().stream()
                .mapToInt(ShoppingListItem::getSortOrder)
                .max()
                .orElse(-1) + 1;

        ShoppingListItem item = new ShoppingListItem(list, name, quantity, ShoppingCategory.OTHER, List.of(), Map.of(), nextOrder);
        item.setCustom(true);
        list.getItems().add(item);
        list.setUpdatedAt(Instant.now());
        shoppingListRepository.save(list);

        return item;
    }

    @Transactional
    public ShoppingListItem toggleItem(UUID itemId) {
        ShoppingListItem item = shoppingListItemRepository.findById(itemId)
                .orElseThrow(() -> new NoSuchElementException("Shopping list item not found: " + itemId));
        item.setChecked(!item.isChecked());
        item.setUpdatedAt(Instant.now());
        return shoppingListItemRepository.save(item);
    }

    @Transactional
    public void deleteItem(UUID itemId) {
        shoppingListItemRepository.deleteById(itemId);
    }

    @Transactional
    public void clearList() {
        shoppingListRepository.findTopByOrderByCreatedAtAsc().ifPresent(list -> {
            list.getRecipes().clear();
            list.getItems().clear();
            list.setConsolidatedAt(null);
            list.setUpdatedAt(Instant.now());
            shoppingListRepository.save(list);
        });
    }

    public static class EmptySelectionException extends RuntimeException {
        public EmptySelectionException(String message) {
            super(message);
        }
    }
}
