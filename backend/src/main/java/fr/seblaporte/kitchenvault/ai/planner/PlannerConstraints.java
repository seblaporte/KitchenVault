package fr.seblaporte.kitchenvault.ai.planner;

import fr.seblaporte.kitchenvault.generated.model.WeekConstraintsDto;
import org.springframework.lang.Nullable;

import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Contraintes saisies au lancement d'une session de planification. Persistées sur la session
 * (le front ne les envoie qu'au premier message) pour rester disponibles à chaque tour.
 */
public record PlannerConstraints(
        List<String> absenceDays,
        @Nullable String priorityIngredients,
        List<String> thermalConstraintDays,
        @Nullable String freeText
) {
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

    /**
     * Texte décrivant l'envie de l'utilisateur, utilisé pour la recherche sémantique.
     * Vide si l'utilisateur n'a exprimé ni ingrédient ni remarque.
     */
    public String semanticQuery() {
        return Stream.of(priorityIngredients, freeText)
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
