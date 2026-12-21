package fr.seblaporte.kitchenvault.ai.planner;

import java.text.Normalizer;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Recherche tolérante d'un terme culinaire dans un libellé d'ingrédient ou de recette :
 * insensible à la casse, aux accents, aux tirets et aux pluriels simples.
 * {@code "Haricot vert"} reconnaît ainsi {@code "de haricots verts"}, {@code "épinard"}
 * reconnaît {@code "d'épinards frais"} et {@code "poireau"} reconnaît {@code "poireaux"}.
 */
public final class IngredientMatcher {

    /**
     * Formes transformées ou de conserve : un ingrédient « de saison » sous cette forme ne
     * reflète pas la saisonnalité (concentré de tomate, tomates séchées, épinards surgelés…).
     */
    private static final List<IngredientMatcher> PROCESSED_MARKERS = List.of(
            "concentre", "conserve", "seche", "sechee", "sauce", "confit", "confite", "surgele", "surgelee",
            "coulis", "jus", "puree", "poudre", "pesto", "boite").stream()
            .map(IngredientMatcher::of)
            .toList();

    private final Pattern pattern;

    private IngredientMatcher(Pattern pattern) {
        this.pattern = pattern;
    }

    public static IngredientMatcher of(String term) {
        String regex = Arrays.stream(normalize(term).split(" "))
                .filter(token -> !token.isBlank())
                .map(token -> Pattern.quote(singular(token)) + "[sx]?")
                .collect(Collectors.joining(" "));
        return new IngredientMatcher(Pattern.compile("(^| )" + regex + "($| )"));
    }

    public boolean matches(String text) {
        return text != null && pattern.matcher(normalize(text)).find();
    }

    /** Vrai si le libellé désigne une forme transformée (conserve, séché, sauce…). */
    public static boolean isProcessed(String text) {
        return PROCESSED_MARKERS.stream().anyMatch(marker -> marker.matches(text));
    }

    /** Minuscules, sans accents, ponctuation et tirets remplacés par des espaces. */
    public static String normalize(String text) {
        String withoutLigatures = text.replace("œ", "oe").replace("Œ", "Oe").replace("æ", "ae").replace("Æ", "Ae");
        String withoutAccents = Normalizer.normalize(withoutLigatures, Normalizer.Form.NFD).replaceAll("\\p{M}", "");
        return withoutAccents.toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9]+", " ")
                .strip();
    }

    /**
     * Clé de comparaison d'un libellé : normalisé ({@link #normalize}) et chaque mot au singulier.
     * {@code "Tomates cerises"} et {@code "tomate cerise"} ont la même clé.
     */
    public static String key(String text) {
        return Arrays.stream(normalize(text).split(" "))
                .filter(token -> !token.isBlank())
                .map(IngredientMatcher::singular)
                .collect(Collectors.joining(" "));
    }

    private static String singular(String token) {
        if (token.length() > 3 && (token.endsWith("s") || token.endsWith("x"))) {
            return token.substring(0, token.length() - 1);
        }
        return token;
    }
}
