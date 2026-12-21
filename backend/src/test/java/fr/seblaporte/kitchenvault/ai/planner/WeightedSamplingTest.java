package fr.seblaporte.kitchenvault.ai.planner;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class WeightedSamplingTest {

    @Test
    void sample_returnsDistinctItems_atMostCount() {
        List<Integer> items = IntStream.range(0, 10).boxed().toList();

        assertThat(WeightedSampling.sample(items, i -> 1.0, 4, new Random(1))).hasSize(4).doesNotHaveDuplicates();
        assertThat(WeightedSampling.sample(items, i -> 1.0, 50, new Random(1))).containsExactlyInAnyOrderElementsOf(items);
    }

    @Test
    void sample_emptyInputOrZeroCount_returnsEmpty() {
        assertThat(WeightedSampling.sample(List.<String>of(), s -> 1.0, 3, new Random(1))).isEmpty();
        assertThat(WeightedSampling.sample(List.of("a"), s -> 1.0, 0, new Random(1))).isEmpty();
    }

    @Test
    void sample_firstDrawProbabilityIsProportionalToWeight() {
        Random random = new Random(42);
        Map<String, Integer> firsts = new HashMap<>();
        int runs = 20_000;
        for (int i = 0; i < runs; i++) {
            String first = WeightedSampling.sample(List.of("a", "b", "c"),
                    s -> switch (s) { case "a" -> 1.0; case "b" -> 3.0; default -> 6.0; }, 1, random).get(0);
            firsts.merge(first, 1, Integer::sum);
        }

        assertThat(firsts.get("a") / (double) runs).isCloseTo(0.1, within(0.015));
        assertThat(firsts.get("b") / (double) runs).isCloseTo(0.3, within(0.015));
        assertThat(firsts.get("c") / (double) runs).isCloseTo(0.6, within(0.015));
    }
}
