package fr.seblaporte.kitchenvault.ai.planner;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

class IngredientFamiliesTest {

    @ParameterizedTest(name = "refuser \"{0}\" écarte \"{1}\" : {2}")
    @CsvSource(delimiter = '|', value = {
            "porc             | de chorizo                    | true",
            "porc             | de lardons fumés              | true",
            "Porc             | de jambon blanc               | true",
            "viande de porc   | de bacon                      | true",
            "porc             | de blancs de poulet           | false",
            "viande           | de blancs de poulet           | true",
            "viande           | de chorizo                    | true",
            "viande           | de dos de cabillaud           | false",
            "poisson          | de dos de cabillaud           | true",
            "poissons         | de pavés de saumon            | true",
            "poisson          | de crevettes                  | false",
            "fruits de mer    | de crevettes décortiquées     | true",
            "lactose          | de crème liquide              | true",
            "produits laitiers| de parmesan râpé              | true",
            "coriandre        | de coriandre fraîche          | true",
            "coriandre        | de chorizo                    | false",
    })
    void expandedFamilyMatches(String refused, String ingredient, boolean expected) {
        boolean matched = IngredientFamilies.expand(refused).stream()
                .anyMatch(term -> IngredientMatcher.of(term).matches(ingredient));

        assertThat(matched).isEqualTo(expected);
    }

    @Test
    void expand_unknownTerm_isJustTheTermItself() {
        assertThat(IngredientFamilies.expand("coriandre")).containsExactly("coriandre");
    }
}
