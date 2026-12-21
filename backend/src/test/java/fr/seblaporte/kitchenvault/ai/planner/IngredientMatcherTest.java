package fr.seblaporte.kitchenvault.ai.planner;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

class IngredientMatcherTest {

    @ParameterizedTest(name = "\"{0}\" reconnaît \"{1}\" : {2}")
    @CsvSource(delimiter = '|', value = {
            "Poireau          | de poireaux                      | true",
            "Poireau          | de blancs de poireau             | true",
            "Epinard          | de pousses d'épinards frais      | true",
            "épinard          | EPINARDS                         | true",
            "Haricot vert     | de haricots verts                | true",
            "Chou-fleur       | de chou fleur en bouquets        | true",
            "Courge butternut | de courge butternut              | true",
            "boeuf            | de bœuf haché                    | true",
            "porc             | de filet mignon de porc          | true",
            "poisson          | Plat principal - Poissons et fruits de mer | true",
            "Tomate           | de tomates cerise                | true",
            // No partial-word matches.
            "porc             | de porcini                       | false",
            "riz              | de chorizo                       | false",
            "Courge           | de courgettes                    | false",
            "lait             | de laitue                        | false",
    })
    void matches(String term, String text, boolean expected) {
        assertThat(IngredientMatcher.of(term).matches(text)).isEqualTo(expected);
    }

    @ParameterizedTest(name = "\"{0}\" est transformé : {1}")
    @CsvSource(delimiter = '|', value = {
            "de concentré de tomate           | true",
            "de tomates concassées en conserve | true",
            "de tomates séchées à l'huile     | true",
            "d'épinards surgelés              | true",
            "de sauce tomate                  | true",
            "de purée de potiron              | true",
            "de tomates cerise                | false",
            "de poireaux                      | false",
            "de courgettes                    | false",
    })
    void isProcessed(String text, boolean expected) {
        assertThat(IngredientMatcher.isProcessed(text)).isEqualTo(expected);
    }
}
