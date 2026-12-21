package fr.seblaporte.kitchenvault.service.shopping;

import fr.seblaporte.kitchenvault.ai.planner.IngredientMatcher;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Consolidation déterministe des ingrédients d'une liste de courses, sans LLM : exclusion des
 * produits de base, fusion des ingrédients de même nom (accents, casse et pluriels ignorés) et
 * somme des quantités de même unité. Les quantités d'unités incompatibles sont juxtaposées
 * ({@code "200 g + 2"}) plutôt que converties : une somme doit rester vérifiable.
 */
public final class IngredientConsolidator {

    /** Article partitif des libellés Cookidoo : « de carottes », « d'huile », « du sel »… */
    private static final Pattern PARTITIVE = Pattern.compile("^(de la |de l['’]|du |des |de |d['’])", Pattern.CASE_INSENSITIVE);
    private static final Pattern QUANTITY = Pattern.compile(
            "^(\\d+(?:[.,]\\d+)?|[½¼¾])(?:\\s*(?:-|à)\\s*(\\d+(?:[.,]\\d+)?))?\\s*(.*)$");

    /** Un ingrédient d'une recette sélectionnée, tel que synchronisé depuis Cookidoo. */
    public record SourceIngredient(String recipeId, String name, String description) {}

    /** Une ligne de la liste consolidée ; {@code key} identifie l'ingrédient (cache des catégories). */
    public record ConsolidatedLine(String key, String name, String quantity, List<String> sourceRecipeIds) {}

    private final List<String> basicNecessityKeys;

    public IngredientConsolidator(List<String> basicNecessities) {
        this.basicNecessityKeys = basicNecessities.stream().map(IngredientMatcher::key).filter(k -> !k.isBlank()).toList();
    }

    public List<ConsolidatedLine> consolidate(List<SourceIngredient> ingredients) {
        Map<String, Accumulator> byKey = new LinkedHashMap<>();
        for (SourceIngredient ingredient : ingredients) {
            String name = displayName(ingredient.name());
            String key = IngredientMatcher.key(name);
            if (key.isBlank() || isBasicNecessity(key)) {
                continue;
            }
            byKey.computeIfAbsent(key, k -> new Accumulator(k, name)).add(ingredient);
        }
        return byKey.values().stream().map(Accumulator::toLine).toList();
    }

    /**
     * Produit de base : même nom qu'une entrée de la liste, éventuellement suivi d'un qualificatif
     * (« sucre en poudre », « poivre blanc moulu », « beurre doux »). Un complément en « de »
     * désigne un autre produit et n'est pas exclu (« farine de sarrasin », « huile de sésame »).
     */
    boolean isBasicNecessity(String key) {
        for (String basic : basicNecessityKeys) {
            if (key.equals(basic)) {
                return true;
            }
            if (key.startsWith(basic + " ")) {
                String rest = key.substring(basic.length() + 1);
                if (!rest.startsWith("de ") && !rest.startsWith("d ") && !rest.startsWith("du ")) {
                    return true;
                }
            }
        }
        return false;
    }

    static String displayName(String raw) {
        String name = PARTITIVE.matcher(raw == null ? "" : raw.strip()).replaceFirst("").strip();
        return name.isEmpty() ? name : name.substring(0, 1).toUpperCase(Locale.FRENCH) + name.substring(1);
    }

    private static final class Accumulator {
        private final String key;
        private final String name;
        private final Set<String> recipeIds = new LinkedHashSet<>();
        /** Quantités sommées par unité normalisée, dans l'ordre d'apparition. */
        private final Map<String, Amount> amounts = new LinkedHashMap<>();
        private final Set<String> unparsed = new LinkedHashSet<>();

        Accumulator(String key, String name) {
            this.key = key;
            this.name = name;
        }

        void add(SourceIngredient ingredient) {
            recipeIds.add(ingredient.recipeId());
            String description = ingredient.description() == null ? "" : ingredient.description().strip();
            if (description.isEmpty()) {
                return;
            }
            Matcher m = QUANTITY.matcher(description);
            if (!m.matches()) {
                unparsed.add(description);
                return;
            }
            BigDecimal value = parseNumber(m.group(2) != null ? m.group(2) : m.group(1)); // range: upper bound
            String unit = m.group(3).strip();
            Unit normalized = Unit.of(unit);
            amounts.computeIfAbsent(normalized.key(), k -> new Amount(normalized, unit))
                    .add(value.multiply(normalized.factor()));
        }

        ConsolidatedLine toLine() {
            List<String> parts = new ArrayList<>();
            amounts.values().forEach(a -> parts.add(a.format()));
            parts.addAll(unparsed);
            return new ConsolidatedLine(key, name, parts.isEmpty() ? null : String.join(" + ", parts),
                    List.copyOf(recipeIds));
        }
    }

    private static BigDecimal parseNumber(String text) {
        return switch (text) {
            case "½" -> new BigDecimal("0.5");
            case "¼" -> new BigDecimal("0.25");
            case "¾" -> new BigDecimal("0.75");
            default -> new BigDecimal(text.replace(',', '.'));
        };
    }

    /** Unité normalisée : masses en grammes, volumes en millilitres, le reste par libellé. */
    private record Unit(String key, BigDecimal factor, String base) {
        static Unit of(String raw) {
            String k = IngredientMatcher.key(raw);
            return switch (k) {
                case "" -> new Unit("", BigDecimal.ONE, null);
                case "g", "gr", "gramme" -> new Unit("g", BigDecimal.ONE, "g");
                case "kg" -> new Unit("g", BigDecimal.valueOf(1000), "g");
                case "ml" -> new Unit("ml", BigDecimal.ONE, "ml");
                case "cl" -> new Unit("ml", BigDecimal.TEN, "ml");
                case "l", "litre" -> new Unit("ml", BigDecimal.valueOf(1000), "ml");
                default -> new Unit(k, BigDecimal.ONE, null);
            };
        }
    }

    private static final class Amount {
        private final Unit unit;
        private final String label;
        private BigDecimal total = BigDecimal.ZERO;

        Amount(Unit unit, String label) {
            this.unit = unit;
            this.label = label;
        }

        void add(BigDecimal value) {
            total = total.add(value);
        }

        String format() {
            if ("g".equals(unit.base())) {
                return total.compareTo(BigDecimal.valueOf(1000)) >= 0
                        ? number(total.divide(BigDecimal.valueOf(1000))) + " kg" : number(total) + " g";
            }
            if ("ml".equals(unit.base())) {
                return total.compareTo(BigDecimal.valueOf(1000)) >= 0
                        ? number(total.divide(BigDecimal.valueOf(1000))) + " l" : number(total) + " ml";
            }
            if (label.isEmpty()) {
                return number(total);
            }
            return number(total) + " " + plural(label, total);
        }

        /** Pluriel d'une unité simple (« brin » → « brins ») ; les abréviations restent telles quelles. */
        private static String plural(String label, BigDecimal total) {
            boolean simpleWord = label.matches("\\p{L}+") && !label.endsWith("s") && !label.endsWith("x");
            return simpleWord && total.compareTo(BigDecimal.ONE) > 0 ? label + "s" : label;
        }

        private static String number(BigDecimal value) {
            BigDecimal rounded = value.setScale(2, RoundingMode.HALF_UP).stripTrailingZeros();
            return (rounded.scale() <= 0 ? rounded.setScale(0) : rounded).toPlainString().replace('.', ',');
        }
    }
}
