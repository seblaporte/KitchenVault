package fr.seblaporte.kitchenvault.ai.service;

import fr.seblaporte.kitchenvault.entity.Category;
import fr.seblaporte.kitchenvault.entity.Ingredient;
import fr.seblaporte.kitchenvault.entity.Nutrition;
import fr.seblaporte.kitchenvault.entity.NutritionGroup;
import fr.seblaporte.kitchenvault.entity.Recipe;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Texte indexé pour la recherche sémantique d'une recette.
 *
 * <p>Il décrit la recette avec les mots qu'emploie l'utilisateur : nom, type de plat
 * (catégories), ingrédients principaux nettoyés, durée, et un profil nutritionnel
 * qualitatif. Il ne contient ni identifiant technique ni valeurs chiffrées en série :
 * un modèle d'embedding les représente mal et elles rapprochent artificiellement des
 * recettes sans rapport.
 */
public final class RecipeEmbeddingText {

    static final int MAX_INGREDIENTS = 15;
    static final int LIGHT_KCAL = 400;
    static final int HEARTY_KCAL = 700;
    static final int HIGH_PROTEIN_GRAMS = 25;
    static final int HIGH_FIBRE_GRAMS = 8;

    /** Article partitif ou contraction en tête de libellé Cookidoo : « de », « d' », « du », « des »… */
    private static final Pattern LEADING_ARTICLE =
            Pattern.compile("^(de la |de l['’]|de |d['’]|du |des )", Pattern.CASE_INSENSITIVE);

    private RecipeEmbeddingText() {}

    public static String of(Recipe recipe) {
        List<String> sentences = new ArrayList<>();
        sentences.add(recipe.getName());

        String categories = recipe.getCategories().stream()
                .map(Category::getName)
                .sorted()
                .collect(Collectors.joining(", "));
        if (!categories.isBlank()) {
            sentences.add("Type de plat : " + categories);
        }

        String ingredients = recipe.getIngredientGroups().stream()
                .flatMap(g -> g.getIngredients().stream())
                .map(Ingredient::getName)
                .map(RecipeEmbeddingText::cleanIngredient)
                .filter(name -> !name.isBlank())
                .distinct()
                .limit(MAX_INGREDIENTS)
                .collect(Collectors.joining(", "));
        if (!ingredients.isBlank()) {
            sentences.add("Ingrédients : " + ingredients);
        }

        List<String> practical = new ArrayList<>();
        if (recipe.getTotalTimeMinutes() != null && recipe.getTotalTimeMinutes() > 0) {
            practical.add("prêt en " + recipe.getTotalTimeMinutes() + " min");
        }
        if (recipe.getDifficulty() != null && !recipe.getDifficulty().isBlank()) {
            practical.add("difficulté " + recipe.getDifficulty().toLowerCase(Locale.ROOT));
        }
        if (!practical.isEmpty()) {
            sentences.add(capitalize(String.join(", ", practical)));
        }

        List<String> nutrition = nutritionProfile(recipe);
        if (!nutrition.isEmpty()) {
            sentences.add(capitalize(String.join(", ", nutrition)));
        }

        return String.join(". ", sentences) + ".";
    }

    /** « de pousses d'épinards frais » → « pousses d'épinards frais » ; « de brocoli, détaillé en bouquets » → « brocoli ». */
    static String cleanIngredient(String name) {
        if (name == null) {
            return "";
        }
        String withoutPreparation = name.split(",", 2)[0].strip();
        return LEADING_ARTICLE.matcher(withoutPreparation).replaceFirst("").strip();
    }

    /** Qualificatifs par portion : plat léger ou copieux, riche en protéines, riche en fibres. */
    static List<String> nutritionProfile(Recipe recipe) {
        Optional<NutritionGroup> perPortion = recipe.getNutritionGroups().stream()
                .filter(g -> g.getUnitNotation() != null && g.getUnitNotation().toLowerCase(Locale.ROOT).startsWith("portion"))
                .filter(g -> g.getQuantity() == null || g.getQuantity() == 1)
                .findFirst();
        if (perPortion.isEmpty()) {
            return List.of();
        }
        List<String> labels = new ArrayList<>();
        value(perPortion.get(), "kcal").ifPresent(kcal -> {
            if (kcal < LIGHT_KCAL) {
                labels.add("plat léger");
            } else if (kcal > HEARTY_KCAL) {
                labels.add("plat copieux");
            }
        });
        value(perPortion.get(), "protein").filter(p -> p >= HIGH_PROTEIN_GRAMS)
                .ifPresent(p -> labels.add("riche en protéines"));
        value(perPortion.get(), "dietaryFibre").filter(f -> f >= HIGH_FIBRE_GRAMS)
                .ifPresent(f -> labels.add("riche en fibres"));
        return labels;
    }

    private static Optional<Double> value(NutritionGroup group, String type) {
        return group.getNutritions().stream()
                .filter(n -> type.equalsIgnoreCase(n.getType()))
                .map(Nutrition::getNumber)
                .filter(n -> n != null)
                .map(BigDecimal::doubleValue)
                .findFirst();
    }

    private static String capitalize(String text) {
        return text.isEmpty() ? text : Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }
}
