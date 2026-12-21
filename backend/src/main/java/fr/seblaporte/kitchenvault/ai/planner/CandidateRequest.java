package fr.seblaporte.kitchenvault.ai.planner;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;

/**
 * Demande de tirage de recettes candidates pour le planificateur hebdomadaire.
 *
 * @param weekStart          lundi de la semaine planifiée (sert à calculer la fenêtre de rotation)
 * @param excludedIds        recettes jamais proposables (ex. déjà présentes dans la semaine)
 * @param alreadyProposedIds recettes déjà proposées dans la conversation : exclues tant que le
 *                           catalogue le permet, réintégrées en tout dernier recours
 * @param semanticQuery       envie exprimée par l'utilisateur (ingrédients, style…), peut être vide
 * @param excludedIngredients ingrédients refusés : toute recette qui les mentionne est écartée
 * @param maxTotalMinutes     durée totale maximale exigée pour tous les repas, sinon null
 * @param count               nombre de candidates souhaité
 */
public record CandidateRequest(
        LocalDate weekStart,
        Set<String> excludedIds,
        Set<String> alreadyProposedIds,
        String semanticQuery,
        List<String> excludedIngredients,
        Integer maxTotalMinutes,
        int count
) {
    public CandidateRequest {
        excludedIds = excludedIds == null ? Set.of() : Set.copyOf(excludedIds);
        alreadyProposedIds = alreadyProposedIds == null ? Set.of() : Set.copyOf(alreadyProposedIds);
        excludedIngredients = excludedIngredients == null ? List.of() : List.copyOf(excludedIngredients);
    }

    /** Demande sans exclusion d'ingrédient ni limite de durée. */
    public CandidateRequest(LocalDate weekStart, Set<String> excludedIds, Set<String> alreadyProposedIds,
                            String semanticQuery, int count) {
        this(weekStart, excludedIds, alreadyProposedIds, semanticQuery, List.of(), null, count);
    }

    public boolean hasSemanticQuery() {
        return semanticQuery != null && !semanticQuery.isBlank();
    }
}
