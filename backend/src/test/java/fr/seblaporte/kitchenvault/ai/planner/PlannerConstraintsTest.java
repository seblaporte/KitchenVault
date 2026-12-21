package fr.seblaporte.kitchenvault.ai.planner;

import com.fasterxml.jackson.databind.ObjectMapper;
import fr.seblaporte.kitchenvault.generated.model.WeekConstraintsDto;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class PlannerConstraintsTest {

    @Test
    void from_null_returnsNull() {
        assertThat(PlannerConstraints.from(null)).isNull();
    }

    @Test
    void from_copiesAllFields_andNormalizesNullLists() {
        WeekConstraintsDto dto = new WeekConstraintsDto().priorityIngredients("courgettes").freeText("léger");
        dto.setAbsenceDays(null);
        dto.setThermalConstraintDays(null);

        PlannerConstraints constraints = PlannerConstraints.from(dto);

        assertThat(constraints.priorityIngredients()).isEqualTo("courgettes");
        assertThat(constraints.freeText()).isEqualTo("léger");
        assertThat(constraints.absenceDays()).isEmpty();
        assertThat(constraints.thermalConstraintDays()).isEmpty();
    }

    @Test
    void semanticQuery_combinesIngredientsAndFreeText() {
        PlannerConstraints constraints = new PlannerConstraints(List.of("MONDAY"), " saumon, épinards ", List.of(), "plutôt asiatique");

        assertThat(constraints.semanticQuery()).isEqualTo("saumon, épinards. plutôt asiatique");
    }

    @Test
    void semanticQuery_isEmpty_whenNoDesireExpressed() {
        PlannerConstraints constraints = new PlannerConstraints(List.of("MONDAY"), " ", List.of("TUESDAY"), null);

        assertThat(constraints.semanticQuery()).isEmpty();
    }

    @Test
    void toPromptSection_listsOnlyProvidedConstraints() {
        PlannerConstraints constraints = new PlannerConstraints(List.of("MONDAY"), null, List.of("FRIDAY", "SATURDAY"), "");

        assertThat(constraints.toPromptSection())
                .isEqualTo("Jours d'absence : MONDAY\nJours sans four : FRIDAY, SATURDAY\n");
    }

    @Test
    void jsonRoundTrip_preservesConstraints() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        PlannerConstraints original = new PlannerConstraints(List.of("MONDAY"), "poulet", List.of("FRIDAY"), "rapide");

        PlannerConstraints restored = mapper.readValue(mapper.writeValueAsString(original), PlannerConstraints.class);

        assertThat(restored).isEqualTo(original);
    }
}
