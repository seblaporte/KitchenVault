package fr.seblaporte.kitchenvault.ai.agent;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import dev.langchain4j.model.output.structured.Description;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

@Description("intention culinaire extraite de la demande de l'utilisateur")
@JsonIgnoreProperties(ignoreUnknown = true)
public record PlannerIntent(
        @Description("envie positive reformulée en quelques mots-clés culinaires pour une recherche de recettes " +
                "(ingrédients souhaités, type de cuisine, style de plat). Exemples : 'poisson, légumes verts', " +
                "'cuisine asiatique, wok', 'plats réconfortants mijotés'. null si aucune envie positive n'est exprimée.")
        String desire,

        @Description("ingrédients ou familles d'ingrédients que l'utilisateur ne veut PAS, au singulier, en minuscules. " +
                "Exemples : 'porc', 'champignon', 'coriandre'. Liste vide si aucun.")
        List<String> excludedIngredients,

        @Description("temps total maximal en minutes, uniquement si l'utilisateur l'exige pour TOUS les repas " +
                "(ex. 'que des plats rapides' → 30). null si non exprimé ou si cela ne concerne que certains jours.")
        Integer maxTotalMinutes
) {
    public static final PlannerIntent EMPTY = new PlannerIntent(null, List.of(), null);

    public PlannerIntent {
        excludedIngredients = excludedIngredients == null ? List.of()
                : excludedIngredients.stream().filter(s -> s != null && !s.isBlank()).map(String::strip).toList();
        if (desire != null && desire.isBlank()) {
            desire = null;
        }
        if (maxTotalMinutes != null && maxTotalMinutes <= 0) {
            maxTotalMinutes = null;
        }
    }

    @JsonIgnore
    public boolean isEmpty() {
        return desire == null && excludedIngredients.isEmpty() && maxTotalMinutes == null;
    }

    /**
     * Combine l'intention de fond (contraintes de la session) avec celle du message courant :
     * l'envie et le temps maximal du message priment pour ce tour, les exclusions s'additionnent.
     */
    public PlannerIntent mergedWith(PlannerIntent turn) {
        if (turn == null || turn.isEmpty()) {
            return this;
        }
        LinkedHashSet<String> exclusions = new LinkedHashSet<>(excludedIngredients);
        exclusions.addAll(turn.excludedIngredients());
        return new PlannerIntent(
                turn.desire() != null ? turn.desire() : desire,
                new ArrayList<>(exclusions),
                turn.maxTotalMinutes() != null ? turn.maxTotalMinutes() : maxTotalMinutes);
    }
}
