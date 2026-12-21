package fr.seblaporte.kitchenvault.service.shopping;

import fr.seblaporte.kitchenvault.service.shopping.IngredientConsolidator.ConsolidatedLine;
import fr.seblaporte.kitchenvault.service.shopping.IngredientConsolidator.SourceIngredient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class IngredientConsolidatorTest {

    private final IngredientConsolidator consolidator = new IngredientConsolidator(
            List.of("eau", "sel", "poivre", "huile", "huile d'olive", "sucre", "farine", "beurre"));

    @Test
    void sumsQuantitiesOfTheSameUnit_acrossRecipes_andKeepsEverySource() {
        List<ConsolidatedLine> lines = consolidator.consolidate(List.of(
                new SourceIngredient("r1", "de carottes", "150 g"),
                new SourceIngredient("r2", "de carotte", "200 g"),
                new SourceIngredient("r3", "de Carottes", "0,7 kg")));

        assertThat(lines).singleElement().satisfies(line -> {
            assertThat(line.name()).isEqualTo("Carottes");
            assertThat(line.quantity()).isEqualTo("1,05 kg");
            assertThat(line.sourceRecipeIds()).containsExactly("r1", "r2", "r3");
        });
    }

    @Test
    void juxtaposesIncompatibleUnits_insteadOfConvertingThem() {
        List<ConsolidatedLine> lines = consolidator.consolidate(List.of(
                new SourceIngredient("r1", "gousses d'ail", "2"),
                new SourceIngredient("r2", "gousses d'ail", "1"),
                new SourceIngredient("r3", "gousse d'ail", "10 g")));

        assertThat(lines).singleElement().extracting(ConsolidatedLine::quantity).isEqualTo("3 + 10 g");
    }

    @Test
    void convertsVolumes_andPluralizesSimpleUnits() {
        List<ConsolidatedLine> lines = consolidator.consolidate(List.of(
                new SourceIngredient("r1", "de lait de coco", "40 cl"),
                new SourceIngredient("r2", "de lait de coco", "0,6 l"),
                new SourceIngredient("r1", "de romarin frais", "1 brin"),
                new SourceIngredient("r2", "de romarin frais", "2 brins"),
                new SourceIngredient("r1", "de crème", "1 c. à soupe"),
                new SourceIngredient("r2", "de crème", "2 c. à soupe")));

        assertThat(lines).extracting(ConsolidatedLine::name, ConsolidatedLine::quantity).containsExactly(
                org.assertj.core.groups.Tuple.tuple("Lait de coco", "1 l"),
                org.assertj.core.groups.Tuple.tuple("Romarin frais", "3 brins"),
                org.assertj.core.groups.Tuple.tuple("Crème", "3 c. à soupe"));
    }

    @Test
    void keepsUnparseableQuantities_andIgnoresMissingOnes() {
        List<ConsolidatedLine> lines = consolidator.consolidate(List.of(
                new SourceIngredient("r1", "de persil", "quelques feuilles"),
                new SourceIngredient("r2", "de persil", null),
                new SourceIngredient("r3", "de persil", "½ botte"),
                new SourceIngredient("r1", "de ciboulette", "")));

        assertThat(lines).extracting(ConsolidatedLine::quantity).containsExactly("0,5 botte + quelques feuilles", null);
    }

    @Test
    void rangesUseTheUpperBound() {
        assertThat(consolidator.consolidate(List.of(new SourceIngredient("r1", "d'œufs", "2-3"))))
                .singleElement().extracting(ConsolidatedLine::quantity).isEqualTo("3");
    }

    @ParameterizedTest
    @CsvSource({
            "du sel, true",
            "de sel fin, true",
            "de poivre blanc moulu, true",
            "de sucre en poudre, true",
            "de beurre doux, true",
            "d'huile d'olive, true",
            "d'eau, true",
            "de farine de sarrasin, false",
            "d'huile de sésame, false",
            "d'eau de fleur d'oranger, false",
            "de sucre de canne, false",
            "de carottes, false"
    })
    void filtersBasicNecessitiesInCode(String name, boolean basic) {
        List<ConsolidatedLine> lines = consolidator.consolidate(List.of(new SourceIngredient("r1", name, "10 g")));

        assertThat(lines.isEmpty()).as(name).isEqualTo(basic);
    }

    @Test
    void stripsThePartitiveArticleFromTheDisplayedName() {
        assertThat(IngredientConsolidator.displayName("de la crème fraîche")).isEqualTo("Crème fraîche");
        assertThat(IngredientConsolidator.displayName("d'échalotes")).isEqualTo("Échalotes");
        assertThat(IngredientConsolidator.displayName("des pois chiches")).isEqualTo("Pois chiches");
        assertThat(IngredientConsolidator.displayName("oignons nouveaux")).isEqualTo("Oignons nouveaux");
    }
}
