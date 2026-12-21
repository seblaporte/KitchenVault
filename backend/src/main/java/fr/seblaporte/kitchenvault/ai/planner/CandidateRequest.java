package fr.seblaporte.kitchenvault.ai.planner;

import java.time.LocalDate;
import java.util.Set;

/**
 * Demande de tirage de recettes candidates pour le planificateur hebdomadaire.
 *
 * @param weekStart          lundi de la semaine planifiée (sert à calculer la fenêtre de rotation)
 * @param excludedIds        recettes jamais proposables (ex. déjà présentes dans la semaine)
 * @param alreadyProposedIds recettes déjà proposées dans la conversation : exclues tant que le
 *                           catalogue le permet, réintégrées en tout dernier recours
 * @param semanticQuery      envie exprimée par l'utilisateur (ingrédients, style…), peut être vide
 * @param count              nombre de candidates souhaité
 */
public record CandidateRequest(
        LocalDate weekStart,
        Set<String> excludedIds,
        Set<String> alreadyProposedIds,
        String semanticQuery,
        int count
) {
    public CandidateRequest {
        excludedIds = excludedIds == null ? Set.of() : Set.copyOf(excludedIds);
        alreadyProposedIds = alreadyProposedIds == null ? Set.of() : Set.copyOf(alreadyProposedIds);
    }

    public boolean hasSemanticQuery() {
        return semanticQuery != null && !semanticQuery.isBlank();
    }
}
