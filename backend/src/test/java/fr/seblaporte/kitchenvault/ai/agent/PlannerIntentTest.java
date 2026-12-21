package fr.seblaporte.kitchenvault.ai.agent;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class PlannerIntentTest {

    @Test
    void constructor_normalizesBlankAndInvalidValues() {
        PlannerIntent intent = new PlannerIntent("  ", Arrays.asList(" porc ", "", null), 0);

        assertThat(intent.desire()).isNull();
        assertThat(intent.excludedIngredients()).containsExactly("porc");
        assertThat(intent.maxTotalMinutes()).isNull();
    }

    @Test
    void isEmpty() {
        assertThat(PlannerIntent.EMPTY.isEmpty()).isTrue();
        assertThat(new PlannerIntent(null, null, null).isEmpty()).isTrue();
        assertThat(new PlannerIntent("poisson", List.of(), null).isEmpty()).isFalse();
    }

    @Test
    void mergedWith_turnDesireAndTimeWin_exclusionsAccumulate() {
        PlannerIntent base = new PlannerIntent("plats mijotés", List.of("porc"), 45);
        PlannerIntent turn = new PlannerIntent("poisson", List.of("coriandre", "porc"), 30);

        PlannerIntent merged = base.mergedWith(turn);

        assertThat(merged.desire()).isEqualTo("poisson");
        assertThat(merged.excludedIngredients()).containsExactly("porc", "coriandre");
        assertThat(merged.maxTotalMinutes()).isEqualTo(30);
    }

    @Test
    void mergedWith_emptyOrNullTurn_keepsBase() {
        PlannerIntent base = new PlannerIntent("plats mijotés", List.of("porc"), 45);

        assertThat(base.mergedWith(null)).isEqualTo(base);
        assertThat(base.mergedWith(PlannerIntent.EMPTY)).isEqualTo(base);
        assertThat(base.mergedWith(new PlannerIntent(null, List.of("céleri"), null)).desire()).isEqualTo("plats mijotés");
    }
}
