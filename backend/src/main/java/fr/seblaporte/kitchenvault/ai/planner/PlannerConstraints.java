package fr.seblaporte.kitchenvault.ai.planner;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import fr.seblaporte.kitchenvault.ai.agent.PlannerIntent;
import fr.seblaporte.kitchenvault.generated.model.WeekConstraintsDto;
import org.springframework.lang.Nullable;

import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Contraintes saisies au lancement d'une session de planification. Persistées sur la session
 * (le front ne les envoie qu'au premier message) pour rester disponibles à chaque tour.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record PlannerConstraints(
        List<String> absenceDays,
        @Nullable String priorityIngredients,
        List<String> thermalConstraintDays,
        @Nullable String freeText,
        @Nullable PlannerIntent intent
) {
    public PlannerConstraints(List<String> absenceDays, @Nullable String priorityIngredients,
                              List<String> thermalConstraintDays, @Nullable String freeText) {
        this(absenceDays, priorityIngredients, thermalConstraintDays, freeText, null);
    }

    public PlannerConstraints {
        absenceDays = absenceDays == null ? List.of() : List.copyOf(absenceDays);
        thermalConstraintDays = thermalConstraintDays == null ? List.of() : List.copyOf(thermalConstraintDays);
    }

    public static @Nullable PlannerConstraints from(@Nullable WeekConstraintsDto dto) {
        if (dto == null) {
            return null;
        }
        return new PlannerConstraints(dto.getAbsenceDays(), dto.getPriorityIngredients(),
                dto.getThermalConstraintDays(), dto.getFreeText());
    }

    /** Copie portant l'intention extraite du texte libre par le LLM. */
    public PlannerConstraints withIntent(@Nullable PlannerIntent extracted) {
        return new PlannerConstraints(absenceDays, priorityIngredients, thermalConstraintDays, freeText, extracted);
    }

    /**
     * Texte soumis à l'extraction d'intention : les remarques libres. Les ingrédients
     * prioritaires sont déjà structurés et vont directement dans la requête sémantique.
     */
    public String intentSource() {
        return freeText == null ? "" : freeText.strip();
    }

    /**
     * Texte décrivant l'envie de l'utilisateur, utilisé pour la recherche sémantique : les
     * ingrédients prioritaires, plus l'envie extraite des remarques — ou les remarques brutes
     * si l'extraction n'a pas pu avoir lieu. Vide si rien n'a été exprimé.
     */
    public String semanticQuery() {
        String desire = intent != null ? intent.desire() : freeText;
        return Stream.of(priorityIngredients, desire)
                .filter(s -> s != null && !s.isBlank())
                .map(String::strip)
                .collect(Collectors.joining(". "));
    }

    public String toPromptSection() {
        StringBuilder sb = new StringBuilder();
        if (!absenceDays.isEmpty()) {
            sb.append("Jours d'absence : ").append(String.join(", ", absenceDays)).append("\n");
        }
        if (priorityIngredients != null && !priorityIngredients.isBlank()) {
            sb.append("Ingrédients prioritaires : ").append(priorityIngredients).append("\n");
        }
        if (!thermalConstraintDays.isEmpty()) {
            sb.append("Jours sans four : ").append(String.join(", ", thermalConstraintDays)).append("\n");
        }
        if (freeText != null && !freeText.isBlank()) {
            sb.append("Remarques : ").append(freeText).append("\n");
        }
        return sb.toString();
    }
}
