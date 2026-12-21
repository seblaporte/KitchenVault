package fr.seblaporte.kitchenvault.repository;

import org.springframework.lang.Nullable;

/** Projection légère (recette, catégorie) utilisée par la sélection des candidates du planificateur. */
public record RecipeCategoryRow(String recipeId, String recipeName, @Nullable Integer totalTimeMinutes,
                                @Nullable String categoryName) {}
