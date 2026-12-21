package fr.seblaporte.kitchenvault.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import java.util.List;

@ConfigurationProperties(prefix = "ai")
@Validated
public record AiProperties(
        @Valid @NotNull OvhProperties ovh,
        @Valid @NotNull OvhEmbeddingProperties ovhEmbedding,
        @Valid @NotNull ShoppingListProperties shoppingList,
        @Valid @NotNull PlannerProperties planner
) {

    public record OvhProperties(
            String apiKey,
            @NotBlank String modelName,
            @NotBlank String baseUrl
    ) {}

    public record OvhEmbeddingProperties(
            String apiKey,
            @NotBlank String modelName,
            @NotBlank String baseUrl,
            int dimension
    ) {}

    public record ShoppingListProperties(
            @NotNull List<String> basicNecessities
    ) {}

    /**
     * Réglages de la sélection des recettes candidates du planificateur hebdomadaire.
     *
     * @param rotationDays               fenêtre (avant et après la semaine) d'exclusion des recettes déjà planifiées
     * @param candidateCount             nombre de candidates soumises au LLM pour une génération initiale
     * @param modificationCandidateCount nombre de candidates pour une modification ponctuelle
     * @param favoriteWeight             poids relatif d'une recette favorite dans le tirage
     * @param discoveryWeight            poids relatif d'une recette « à découvrir » dans le tirage
     * @param semanticWeight             bonus maximal d'une recette proche de l'envie exprimée
     * @param semanticPoolSize           nombre de recettes remontées par la recherche vectorielle
     * @param seasonalWeight             poids relatif d'une recette contenant un légume de saison
     * @param favoriteQuota              part minimale des candidates réservée aux favoris (si disponibles)
     * @param discoveryQuota             part minimale des candidates réservée aux recettes à découvrir
     * @param mealCategoryPrefixes       préfixes des catégories de plats servables au déjeuner/dîner ;
     *                                   une recette sans aucune de ces catégories (dessert, apéritif…) est
     *                                   écartée. Liste vide : pas de filtre.
     * @param intentExtractionEnabled    active l'extraction LLM de l'envie / des exclusions du texte libre
     */
    public record PlannerProperties(
            @PositiveOrZero int rotationDays,
            @Min(1) int candidateCount,
            @Min(1) int modificationCandidateCount,
            @Positive double favoriteWeight,
            @Positive double discoveryWeight,
            @PositiveOrZero double semanticWeight,
            @Min(1) int semanticPoolSize,
            @Positive double seasonalWeight,
            @DecimalMin("0.0") @DecimalMax("1.0") double favoriteQuota,
            @DecimalMin("0.0") @DecimalMax("1.0") double discoveryQuota,
            List<String> mealCategoryPrefixes,
            boolean intentExtractionEnabled
    ) {
        public PlannerProperties {
            mealCategoryPrefixes = mealCategoryPrefixes == null ? List.of() : List.copyOf(mealCategoryPrefixes);
        }
    }
}
