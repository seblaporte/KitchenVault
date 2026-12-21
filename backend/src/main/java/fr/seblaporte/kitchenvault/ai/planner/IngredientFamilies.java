package fr.seblaporte.kitchenvault.ai.planner;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Développe un ingrédient refusé en la famille d'ingrédients concrets qu'il désigne : « porc »
 * doit aussi écarter le chorizo, les lardons ou le jambon, qu'aucune recette ne nomme « porc ».
 *
 * <p>Fait en code plutôt que par le LLM : l'extraction d'intention renvoie le mot employé par
 * l'utilisateur (« sans porc » → {@code porc}), et un oubli dans une énumération générée
 * laisserait passer un plat refusé.
 */
public final class IngredientFamilies {

    private static final List<String> PORK = List.of(
            "porc", "chorizo", "jambon", "lardon", "lard", "bacon", "saucisse", "saucisson", "chipolata",
            "pancetta", "coppa", "speck", "prosciutto", "mortadelle", "rillette", "andouille", "andouillette",
            "boudin", "travers", "echine", "poitrine fumee", "filet mignon");

    private static final List<String> FISH = List.of(
            "poisson", "saumon", "thon", "cabillaud", "colin", "merlu", "lieu", "truite", "sardine", "maquereau",
            "bar", "dorade", "daurade", "anchois", "haddock", "sole", "lotte", "eglefin", "hareng");

    private static final List<String> SEAFOOD = List.of(
            "fruits de mer", "crevette", "gambas", "moule", "saint jacques", "noix de saint jacques", "calamar",
            "encornet", "seiche", "poulpe", "homard", "langoustine", "crabe", "huitre", "palourde", "surimi");

    private static final List<String> MEAT = concat(PORK, List.of(
            "viande", "boeuf", "veau", "agneau", "mouton", "poulet", "volaille", "dinde", "canard", "lapin",
            "pintade", "steak", "bavette", "entrecote", "haché", "merguez", "magret", "gesier", "foie gras"));

    private static final List<String> DAIRY = List.of(
            "lait", "creme", "beurre", "fromage", "yaourt", "mascarpone", "ricotta", "mozzarella", "parmesan",
            "gruyere", "emmental", "comte", "feta", "chevre", "roquefort", "bleu", "reblochon", "raclette",
            "fromage blanc", "faisselle", "burrata", "cheddar");

    /** Clé : terme normalisé employé par l'utilisateur ; valeur : termes concrets à écarter. */
    private static final Map<String, List<String>> FAMILIES = Map.ofEntries(
            Map.entry("porc", PORK),
            Map.entry("charcuterie", PORK),
            Map.entry("poisson", FISH),
            Map.entry("fruits de mer", SEAFOOD),
            Map.entry("produit de la mer", concat(FISH, SEAFOOD)),
            Map.entry("viande", MEAT),
            Map.entry("lactose", DAIRY),
            Map.entry("produit laitier", DAIRY),
            Map.entry("laitage", DAIRY));

    private IngredientFamilies() {}

    /** Le terme lui-même, suivi des ingrédients concrets de sa famille s'il en désigne une. */
    public static Set<String> expand(String term) {
        Set<String> expanded = new LinkedHashSet<>();
        expanded.add(term);
        IngredientMatcher termMatcher = IngredientMatcher.of(term);
        FAMILIES.forEach((family, members) -> {
            if (termMatcher.matches(family) || IngredientMatcher.of(family).matches(term)) {
                expanded.addAll(members);
            }
        });
        return expanded;
    }

    private static List<String> concat(List<String> a, List<String> b) {
        return java.util.stream.Stream.concat(a.stream(), b.stream()).toList();
    }
}
