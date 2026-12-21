package fr.seblaporte.kitchenvault.repository;

/** Projection légère (recette, nom d'ingrédient) utilisée par la sélection des candidates du planificateur. */
public record RecipeIngredientRow(String recipeId, String ingredientName) {}
