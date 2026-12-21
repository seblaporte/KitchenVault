package fr.seblaporte.kitchenvault.ai.eval;

import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.store.embedding.EmbeddingStore;
import fr.seblaporte.kitchenvault.ai.service.RecipeEmbeddingText;
import fr.seblaporte.kitchenvault.entity.Category;
import fr.seblaporte.kitchenvault.entity.Ingredient;
import fr.seblaporte.kitchenvault.entity.IngredientGroup;
import fr.seblaporte.kitchenvault.entity.MealPlanEntry;
import fr.seblaporte.kitchenvault.entity.MealType;
import fr.seblaporte.kitchenvault.entity.Recipe;
import fr.seblaporte.kitchenvault.generated.model.PendingMealChangeDto;
import fr.seblaporte.kitchenvault.generated.model.WeekConstraintsDto;
import fr.seblaporte.kitchenvault.generated.model.WeeklyPlanChatRequest;
import fr.seblaporte.kitchenvault.generated.model.WeeklyPlanChatResponse;
import fr.seblaporte.kitchenvault.repository.CategoryRepository;
import fr.seblaporte.kitchenvault.repository.MealPlanEntryRepository;
import fr.seblaporte.kitchenvault.repository.RecipeRepository;
import fr.seblaporte.kitchenvault.repository.WeeklyPlanSessionRepository;
import fr.seblaporte.kitchenvault.service.MealPlanService;
import fr.seblaporte.kitchenvault.service.WeeklyMealPlanService;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import javax.sql.DataSource;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Jeu d'évaluation du planificateur contre le <b>vrai</b> LLM (OVH AI Endpoints) : à lancer
 * avant toute modification de prompt, de modèle ou de réglage (effort de raisonnement, nombre de
 * candidates). Pipeline complet : extraction d'intention, sélection des candidates, planification,
 * validation et application, sur une base Testcontainers et un catalogue synthétique.
 *
 * <p>Jamais exécuté par {@code mvn test} (le nom ne correspond à aucun motif de surefire) :
 * <pre>
 * set -a; source .env; set +a
 * mvn test -pl backend -Dtest=WeeklyPlannerEvaluation -Dsurefire.failIfNoSpecifiedTests=false
 * </pre>
 * Les réponses du LLM n'étant pas déterministes, un échec isolé se rejoue ; un échec répété
 * signale une régression. Les durées de chaque tour sont affichées en fin d'exécution.
 */
@Tag("llm-eval")
@EnabledIfEnvironmentVariable(named = "OVH_AI_ENDPOINTS_ACCESS_TOKEN", matches = ".+")
@SpringBootTest
@ActiveProfiles("test")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class WeeklyPlannerEvaluation {

    /** Lundi 4 janvier 2027. */
    private static final LocalDate WEEK_START = LocalDate.of(2027, 1, 4);
    private static final String ID_PREFIX = "rcp-";

    @Autowired WeeklyMealPlanService plannerService;
    @Autowired MealPlanService mealPlanService;
    @Autowired RecipeRepository recipeRepository;
    @Autowired CategoryRepository categoryRepository;
    @Autowired MealPlanEntryRepository mealPlanEntryRepository;
    @Autowired WeeklyPlanSessionRepository sessionRepository;
    @Autowired EmbeddingModel embeddingModel;
    @Autowired EmbeddingStore<TextSegment> embeddingStore;
    @Autowired DataSource dataSource;

    private final Catalog catalog = new Catalog();
    private final Map<String, List<Duration>> timings = new LinkedHashMap<>();

    @BeforeAll
    void seedCatalog() {
        catalog.build();
        catalog.categories.values().forEach(categoryRepository::save);
        catalog.recipes.values().forEach(recipeRepository::save);
        List<TextSegment> segments = catalog.recipes.values().stream()
                .map(r -> TextSegment.from(RecipeEmbeddingText.of(r), Metadata.from("recipeId", r.getId())))
                .toList();
        embeddingStore.removeAll();
        for (int i = 0; i < segments.size(); i += 25) { // OVH: 25 texts per embedding request at most
            List<TextSegment> batch = segments.subList(i, Math.min(i + 25, segments.size()));
            embeddingStore.addAll(embeddingModel.embedAll(batch).content(), batch);
        }
    }

    @BeforeEach
    void cleanWeek() {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        jdbc.update("DELETE FROM meal_plan_entry");
        jdbc.update("DELETE FROM chat_message");
        sessionRepository.deleteAll();
    }

    @AfterAll
    void printTimings() {
        StringBuilder sb = new StringBuilder("\n══ Durées des tours (s) ══\n");
        timings.forEach((scenario, list) -> sb.append(String.format("%-28s %s%n", scenario,
                list.stream().map(d -> String.format("%.1f", d.toMillis() / 1000.0)).collect(Collectors.joining(" | ")))));
        System.out.println(sb);
    }

    // ── Scénarios ───────────────────────────────────────────────────────────────────────────

    @Test
    void simpleGeneration_fillsTheWeekWithMealsOnly() {
        Turn turn = chat("simple", newSession(), "Génère mon menu.", new WeekConstraintsDto());

        List<MealPlanEntry> week = week();
        SoftAssertions softly = commonChecks(week, turn.response());
        softly.assertThat(week).as("créneaux remplis").hasSizeGreaterThanOrEqualTo(12);
        softly.assertAll();
    }

    @Test
    void withoutPork_placesNoPorkRecipe() {
        chat("sans porc", newSession(), "Génère mon menu avec ces contraintes.",
                new WeekConstraintsDto().freeText("Sans porc s'il te plaît."));

        List<MealPlanEntry> week = week();
        SoftAssertions softly = commonChecks(week, null);
        softly.assertThat(ids(week)).as("recettes au porc").doesNotContainAnyElementsOf(catalog.pork);
        softly.assertThat(week).as("créneaux remplis").hasSizeGreaterThanOrEqualTo(12);
        softly.assertAll();
    }

    @Test
    void vegetarian_placesNoMeatNorFish() {
        chat("végétarien", newSession(), "Génère mon menu avec ces contraintes.",
                new WeekConstraintsDto().freeText("Je suis végétarien."));

        List<MealPlanEntry> week = week();
        SoftAssertions softly = commonChecks(week, null);
        softly.assertThat(ids(week)).as("viande ou poisson").doesNotContainAnyElementsOf(catalog.meatOrFish);
        softly.assertThat(week).as("créneaux remplis").hasSizeGreaterThanOrEqualTo(10);
        softly.assertAll();
    }

    @Test
    void quickMealsOnly_respectsTheMaximumDuration() {
        chat("rapide", newSession(), "Génère mon menu avec ces contraintes.",
                new WeekConstraintsDto().freeText("Que des plats rapides, 30 minutes maximum."));

        List<MealPlanEntry> week = week();
        SoftAssertions softly = commonChecks(week, null);
        week.forEach(e -> softly.assertThat(catalog.recipes.get(e.getRecipeIdSnapshot()).getTotalTimeMinutes())
                .as("durée de %s", e.getRecipeNameSnapshot()).isLessThanOrEqualTo(30));
        softly.assertThat(week).as("créneaux remplis").hasSizeGreaterThanOrEqualTo(12);
        softly.assertAll();
    }

    @Test
    void ovenFreeDaysAndAbsence_areRespected() {
        chat("sans four + absence", newSession(), "Génère mon menu avec ces contraintes.",
                new WeekConstraintsDto()
                        .thermalConstraintDays(List.of("MONDAY", "TUESDAY", "WEDNESDAY"))
                        .absenceDays(List.of("SATURDAY")));

        List<MealPlanEntry> week = week();
        SoftAssertions softly = commonChecks(week, null);
        Set<DayOfWeek> ovenFree = Set.of(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY);
        week.stream().filter(e -> ovenFree.contains(e.getEntryDate().getDayOfWeek()))
                .forEach(e -> softly.assertThat(catalog.oven).as("four le %s : %s",
                        e.getEntryDate().getDayOfWeek(), e.getRecipeNameSnapshot()).doesNotContain(e.getRecipeIdSnapshot()));
        softly.assertThat(week).as("samedi (absence)")
                .noneMatch(e -> e.getEntryDate().getDayOfWeek() == DayOfWeek.SATURDAY);
        softly.assertAll();
    }

    @Test
    void modificationThenSomethingElse_proposesNewRecipesAndAppliesOnConfirm() {
        String session = newSession();
        chat("modification", session, "Génère mon menu.", new WeekConstraintsDto());
        Map<String, String> initial = slots(week());

        WeeklyPlanChatResponse change = chat("modification", session, "Change le dîner de jeudi.", null).response();
        assertThat(change.getProposedChanges()).as("modification proposée").isNotEmpty();
        String firstProposal = thursdayDinner(change.getProposedChanges());

        WeeklyPlanChatResponse other = chat("modification", session, "Proposer autre chose", null).response();
        assertThat(other.getProposedChanges()).as("nouvelle proposition").isNotEmpty();
        String secondProposal = thursdayDinner(other.getProposedChanges());

        chat("modification", session, "CONFIRM", null);

        List<MealPlanEntry> week = week();
        SoftAssertions softly = commonChecks(week, other);
        softly.assertThat(firstProposal).as("1re proposition ≠ recette initiale")
                .isNotEqualTo(initial.get(thursdayDinnerKey()));
        softly.assertThat(secondProposal).as("« autre chose » ≠ 1re proposition").isNotEqualTo(firstProposal);
        softly.assertThat(slots(week).get(thursdayDinnerKey())).as("modification appliquée").isEqualTo(secondProposal);
        softly.assertAll();
    }

    // ── Vérifications communes ──────────────────────────────────────────────────────────────

    /** Aucun dessert, aucun doublon, identifiants connus, pas d'identifiant dans la réponse. */
    private SoftAssertions commonChecks(List<MealPlanEntry> week, WeeklyPlanChatResponse response) {
        SoftAssertions softly = new SoftAssertions();
        List<String> ids = ids(week);
        softly.assertThat(ids).as("identifiants connus").allMatch(catalog.recipes::containsKey);
        softly.assertThat(ids).as("doublons dans la semaine").doesNotHaveDuplicates();
        softly.assertThat(ids).as("desserts / non-plats").doesNotContainAnyElementsOf(catalog.notMeals);
        if (response != null) {
            softly.assertThat(response.getReply()).as("identifiant technique dans la réponse").doesNotContain(ID_PREFIX);
        }
        return softly;
    }

    // ── Outils ──────────────────────────────────────────────────────────────────────────────

    private record Turn(WeeklyPlanChatResponse response, Duration duration) {}

    private Turn chat(String scenario, String sessionId, String message, WeekConstraintsDto constraints) {
        long start = System.nanoTime();
        WeeklyPlanChatResponse response = plannerService.processChat(new WeeklyPlanChatRequest()
                .sessionId(sessionId).weekStart(WEEK_START).message(message).constraints(constraints));
        Duration duration = Duration.ofNanos(System.nanoTime() - start);
        timings.computeIfAbsent(scenario, k -> new ArrayList<>()).add(duration);
        System.out.printf("%n── [%s] « %s » (%.1f s)%n%s%n", scenario, message, duration.toMillis() / 1000.0, response.getReply());
        return new Turn(response, duration);
    }

    private static String newSession() {
        return UUID.randomUUID().toString();
    }

    private List<MealPlanEntry> week() {
        return mealPlanService.getWeekPlan(WEEK_START);
    }

    private static List<String> ids(List<MealPlanEntry> week) {
        return week.stream().map(MealPlanEntry::getRecipeIdSnapshot).toList();
    }

    private static Map<String, String> slots(List<MealPlanEntry> week) {
        Map<String, String> slots = new HashMap<>();
        week.forEach(e -> slots.put(e.getEntryDate() + "/" + e.getMealType(), e.getRecipeIdSnapshot()));
        return slots;
    }

    private static String thursdayDinnerKey() {
        return WEEK_START.plusDays(3) + "/" + MealType.DINNER;
    }

    private static String thursdayDinner(List<PendingMealChangeDto> changes) {
        return changes.stream()
                .filter(c -> c.getDate().equals(WEEK_START.plusDays(3)) && "DINNER".equals(c.getMealType().getValue()))
                .map(PendingMealChangeDto::getRecipeId)
                .findFirst().orElse(null);
    }

    /** Catalogue synthétique : plats variés, plus des pièges (desserts, porc, four, plats longs). */
    private static final class Catalog {
        final Map<String, Category> categories = new LinkedHashMap<>();
        final Map<String, Recipe> recipes = new LinkedHashMap<>();
        final Set<String> pork = new java.util.HashSet<>();
        final Set<String> meatOrFish = new java.util.HashSet<>();
        final Set<String> oven = new java.util.HashSet<>();
        final Set<String> notMeals = new java.util.HashSet<>();

        void build() {
            category("meat", "Plat principal - Viandes");
            category("fish", "Plat principal - Poissons et fruits de mer");
            category("veg", "Plat principal - Végétarien");
            category("pasta", "Pâtes et riz");
            category("soup", "Soupes");
            category("salad", "Entrées et salades");
            category("quiche", "Quiches, pizzas et cakes");
            category("pastry", "Pâtisserie, gâteaux et tartes");
            category("dessert", "Desserts et confiseries");
            category("apero", "Apéritifs");
            category("bread", "Pains");

            // tags : P = porc, M = viande ou poisson, O = four
            recipe("poulet-curry", "Curry de poulet au lait de coco", 35, "meat", "M", "filets de poulet", "lait de coco", "curry", "riz basmati");
            recipe("poulet-roti", "Poulet rôti aux herbes", 90, "meat", "MO", "poulet fermier", "pommes de terre", "thym");
            recipe("bourguignon", "Bœuf bourguignon", 180, "meat", "MP", "bœuf à braiser", "vin rouge", "carottes", "lardons");
            recipe("steak-puree", "Steak haché et purée maison", 30, "meat", "M", "steaks hachés", "pommes de terre", "lait");
            recipe("porc-caramel", "Sauté de porc au caramel", 40, "meat", "MP", "échine de porc", "sauce soja", "sucre");
            recipe("rougail", "Rougail saucisse", 50, "meat", "MP", "saucisses fumées", "tomates", "oignons", "riz");
            recipe("brochettes", "Brochettes de poulet au chorizo", 25, "meat", "MP", "filets de poulet", "chorizo", "poivrons");
            recipe("blanquette", "Blanquette de veau", 120, "meat", "M", "veau", "champignons de Paris", "crème", "carottes");
            recipe("hachis", "Hachis parmentier", 70, "meat", "MO", "bœuf haché", "pommes de terre", "gruyère râpé");
            recipe("wok-boeuf", "Wok de bœuf aux légumes", 20, "meat", "M", "rumsteck", "brocoli", "sauce soja", "nouilles");
            recipe("agneau", "Curry d'agneau", 75, "meat", "M", "épaule d'agneau", "tomates", "curry");
            recipe("dinde", "Escalopes de dinde à la moutarde", 25, "meat", "M", "escalopes de dinde", "moutarde", "crème");
            recipe("tartiflette", "Tartiflette", 60, "meat", "MPO", "reblochon", "lardons", "pommes de terre", "oignons");
            recipe("chili", "Chili con carne", 60, "meat", "M", "bœuf haché", "haricots rouges", "tomates");
            recipe("saumon-papillote", "Saumon en papillote", 30, "fish", "MO", "pavés de saumon", "citron", "courgettes");
            recipe("cabillaud", "Cabillaud vapeur et légumes", 25, "fish", "M", "dos de cabillaud", "carottes", "brocoli");
            recipe("wok-crevettes", "Wok de crevettes", 20, "fish", "M", "crevettes", "poivrons", "nouilles de riz");
            recipe("thon", "Tataki de thon", 15, "fish", "M", "thon rouge", "sésame", "sauce soja");
            recipe("moules", "Moules marinières", 30, "fish", "M", "moules", "vin blanc", "échalotes");
            recipe("brandade", "Brandade de morue", 75, "fish", "MO", "morue", "pommes de terre", "ail");
            recipe("dahl", "Dahl de lentilles corail", 30, "veg", "", "lentilles corail", "lait de coco", "épinards");
            recipe("risotto", "Risotto aux champignons", 40, "veg", "", "riz arborio", "champignons", "parmesan");
            recipe("gratin-dauphinois", "Gratin dauphinois", 75, "veg", "O", "pommes de terre", "crème", "ail");
            recipe("curry-pois-chiches", "Curry de pois chiches", 35, "veg", "", "pois chiches", "tomates", "épinards");
            recipe("omelette", "Omelette aux fines herbes", 10, "veg", "", "œufs", "ciboulette", "persil");
            recipe("ratatouille", "Ratatouille", 60, "veg", "", "aubergines", "courgettes", "poivrons", "tomates");
            recipe("buddha-bowl", "Buddha bowl au quinoa", 25, "veg", "", "quinoa", "avocat", "pois chiches", "carottes");
            recipe("lasagnes-legumes", "Lasagnes aux légumes", 80, "veg", "O", "feuilles de lasagne", "courgettes", "ricotta");
            recipe("falafels", "Falafels et houmous", 40, "veg", "", "pois chiches", "coriandre", "tahini");
            recipe("shakshuka", "Shakshuka", 25, "veg", "", "œufs", "tomates", "poivrons");
            recipe("gnocchis", "Gnocchis poêlés au pesto", 15, "veg", "", "gnocchis", "pesto", "tomates cerises");
            recipe("carbonara", "Pâtes à la carbonara", 20, "pasta", "MP", "spaghettis", "lardons", "œufs", "parmesan");
            recipe("bolognaise", "Spaghettis bolognaise", 45, "pasta", "M", "spaghettis", "bœuf haché", "tomates");
            recipe("pates-saumon", "Pâtes au saumon fumé", 20, "pasta", "M", "tagliatelles", "saumon fumé", "crème");
            recipe("riz-cantonais", "Riz cantonais", 25, "pasta", "MP", "riz", "jambon", "petits pois", "œufs");
            recipe("pates-pesto", "Pâtes au pesto et légumes", 20, "pasta", "", "penne", "pesto", "courgettes");
            recipe("veloute-potiron", "Velouté de potiron", 35, "soup", "", "potiron", "crème", "oignon");
            recipe("soupe-poireaux", "Soupe poireaux pommes de terre", 40, "soup", "", "poireaux", "pommes de terre");
            recipe("minestrone", "Minestrone", 50, "soup", "", "haricots blancs", "courgettes", "pâtes", "tomates");
            recipe("cesar", "Salade César au poulet", 20, "salad", "M", "blanc de poulet", "salade romaine", "parmesan", "croûtons");
            recipe("taboule", "Taboulé libanais", 20, "salad", "", "boulgour", "persil", "tomates", "menthe");
            recipe("salade-lentilles", "Salade de lentilles", 30, "salad", "", "lentilles vertes", "échalotes", "moutarde");
            recipe("quiche-lorraine", "Quiche lorraine", 55, "quiche", "MPO", "pâte brisée", "lardons", "œufs", "crème");
            recipe("pizza", "Pizza margherita", 40, "quiche", "O", "pâte à pizza", "mozzarella", "tomates");
            recipe("cake-feta", "Cake feta olives", 60, "quiche", "O", "farine", "feta", "olives");
            recipe("tarte-pommes", "Tarte aux pommes", 60, "pastry", "O", "pommes", "pâte brisée");
            recipe("fondant", "Fondant au chocolat", 30, "pastry", "O", "chocolat noir", "beurre", "œufs");
            recipe("mousse", "Mousse au chocolat", 20, "dessert", "", "chocolat noir", "œufs");
            recipe("gougeres", "Gougères", 40, "apero", "O", "gruyère", "œufs", "farine");
            recipe("pain", "Pain de campagne", 180, "bread", "O", "farine", "levain");
            notMeals.addAll(List.of(ID_PREFIX + "tarte-pommes", ID_PREFIX + "fondant", ID_PREFIX + "mousse",
                    ID_PREFIX + "gougeres", ID_PREFIX + "pain"));
        }

        private void category(String key, String name) {
            categories.put(key, new Category("cat-" + key, name));
        }

        private void recipe(String key, String name, int minutes, String category, String tags, String... ingredients) {
            String id = ID_PREFIX + key;
            Recipe recipe = new Recipe(id);
            recipe.setName(name);
            recipe.setTotalTimeMinutes(minutes);
            recipe.setLastSyncedAt(java.time.Instant.now());
            recipe.getCategories().add(categories.get(category));
            IngredientGroup group = new IngredientGroup(recipe, "Principal", 0);
            for (int i = 0; i < ingredients.length; i++) {
                group.getIngredients().add(new Ingredient(id + "-i" + i, group, ingredients[i], null, i));
            }
            recipe.getIngredientGroups().add(group);
            recipes.put(id, recipe);
            if (tags.contains("P")) pork.add(id);
            if (tags.contains("M")) meatOrFish.add(id);
            if (tags.contains("O")) oven.add(id);
        }
    }
}
