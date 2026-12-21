package fr.seblaporte.kitchenvault.service;

import fr.seblaporte.kitchenvault.ai.agent.PlannerIntent;
import fr.seblaporte.kitchenvault.ai.agent.PlannerIntentAgent;
import fr.seblaporte.kitchenvault.ai.agent.WeeklyMealPlanAgent;
import fr.seblaporte.kitchenvault.ai.agent.WeeklyPlanAgentResult;
import fr.seblaporte.kitchenvault.ai.agent.WeeklyPlanAgentResult.AgentAction;
import fr.seblaporte.kitchenvault.ai.agent.WeeklyPlanAgentResult.MealSlotAssignment;
import fr.seblaporte.kitchenvault.ai.planner.CandidateRequest;
import fr.seblaporte.kitchenvault.ai.planner.RecipeCandidate;
import fr.seblaporte.kitchenvault.ai.planner.RecipeCandidateSelector;
import fr.seblaporte.kitchenvault.config.AiProperties;
import fr.seblaporte.kitchenvault.entity.Recipe;
import fr.seblaporte.kitchenvault.entity.MealPlanEntry;
import fr.seblaporte.kitchenvault.entity.MealType;
import fr.seblaporte.kitchenvault.entity.RecipeListRole;
import fr.seblaporte.kitchenvault.entity.RecipeListSettings;
import fr.seblaporte.kitchenvault.entity.WeeklyPlanSession;
import fr.seblaporte.kitchenvault.generated.model.WeekConstraintsDto;
import fr.seblaporte.kitchenvault.generated.model.WeeklyPlanChatRequest;
import fr.seblaporte.kitchenvault.generated.model.WeeklyPlanChatResponse;
import fr.seblaporte.kitchenvault.repository.RecipeRepository;
import fr.seblaporte.kitchenvault.repository.WeeklyPlanSessionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.transaction.support.TransactionOperations;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class WeeklyMealPlanServiceTest {

    @Mock WeeklyMealPlanAgent agent;
    @Mock WeeklyPlanSessionRepository sessionRepository;
    @Mock MealPlanService mealPlanService;
    @Mock RecipeRepository recipeRepository;
    @Mock RecipeListService recipeListService;
    @Mock RecipeCandidateSelector candidateSelector;
    @Mock PlannerIntentAgent intentAgent;

    WeeklyMealPlanService service;

    private static final LocalDate WEEK_START = LocalDate.of(2026, 5, 4);
    private static final AiProperties.PlannerProperties PLANNER = planner(true);

    /** Recipes offered by the selector by default: the ids the LLM is allowed to place. */
    private static final List<RecipeCandidate> DEFAULT_CANDIDATES = List.of(
            candidate("r1", "Risotto"),
            candidate("r7", "Risotto aux champignons"),
            candidate("good-recipe", "Recette ok"),
            candidate("bad-recipe", "Recette à éviter"));

    @BeforeEach
    void setUp() {
        service = newService(PLANNER);
        when(candidateSelector.select(any())).thenReturn(DEFAULT_CANDIDATES);
    }

    private WeeklyMealPlanService newService(AiProperties.PlannerProperties planner) {
        return new WeeklyMealPlanService(agent, sessionRepository, mealPlanService, recipeRepository,
                recipeListService, candidateSelector, intentAgent, new AiProperties(null, null, null, planner),
                TransactionOperations.withoutTransaction());
    }

    private static AiProperties.PlannerProperties planner(boolean intentExtraction) {
        return new AiProperties.PlannerProperties(28, 40, 20, 2.0, 1.5, 3.0, 30, 1.5, 0.2, 0.15,
                List.of("Plat principal"), intentExtraction);
    }

    @Test
    void processChat_emptyRecipeBase_throwsEmptyRecipeBaseException() {
        when(recipeRepository.count()).thenReturn(0L);

        WeeklyPlanChatRequest request = buildRequest("Planifie ma semaine");
        assertThatThrownBy(() -> service.processChat(request))
                .isInstanceOf(WeeklyMealPlanService.EmptyRecipeBaseException.class);

        verifyNoInteractions(agent);
    }

    @Test
    void processChat_newSession_createsSessionAndCallsAgent() {
        when(recipeRepository.count()).thenReturn(5L);
        WeeklyPlanSession newSession = new WeeklyPlanSession("session-1", WEEK_START);
        when(sessionRepository.findById("session-1"))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(newSession));
        when(sessionRepository.save(any())).thenReturn(newSession);
        when(mealPlanService.getWeekPlan(WEEK_START)).thenReturn(List.of());
        when(agent.chat(anyString(), anyString(), anyString()))
                .thenReturn(new WeeklyPlanAgentResult("Voici votre menu !", List.of(), List.of(), null));

        WeeklyPlanChatResponse response = service.processChat(buildRequest("Planifie ma semaine"));

        assertThat(response.getReply()).isEqualTo("Voici votre menu !");
        assertThat(response.getProposedChanges()).isNull();
        verify(agent).chat(eq("session-1"), anyString(), eq("Planifie ma semaine"));
    }

    @Test
    void processChat_existingSession_resumesConversation() {
        when(recipeRepository.count()).thenReturn(5L);
        WeeklyPlanSession session = new WeeklyPlanSession("session-1", WEEK_START);
        session.setInitialDone(true);
        when(sessionRepository.findById("session-1")).thenReturn(Optional.of(session));
        when(sessionRepository.save(any())).thenReturn(session);
        when(mealPlanService.getWeekPlan(WEEK_START)).thenReturn(List.of());
        when(agent.chat(anyString(), anyString(), anyString()))
                .thenReturn(new WeeklyPlanAgentResult("Je propose ce changement.", List.of(), List.of(), null));

        WeeklyPlanChatResponse response = service.processChat(buildRequest("Change le dîner de lundi"));

        assertThat(response.getReply()).isEqualTo("Je propose ce changement.");
    }

    @Test
    void processChat_initialGeneration_appliesAssignmentsDirectly() {
        when(recipeRepository.count()).thenReturn(5L);
        WeeklyPlanSession session = new WeeklyPlanSession("session-1", WEEK_START);
        when(sessionRepository.findById("session-1"))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(session));
        when(sessionRepository.save(any())).thenReturn(session);
        when(mealPlanService.getWeekPlan(WEEK_START)).thenReturn(List.of());

        List<MealSlotAssignment> assignments = List.of(
                new MealSlotAssignment("2026-05-05", "DINNER", "r1", "Risotto"));
        when(agent.chat(anyString(), anyString(), anyString()))
                .thenReturn(new WeeklyPlanAgentResult("Menu généré !", List.of(), assignments, null));

        service.processChat(buildRequest("Planifie ma semaine"));

        verify(mealPlanService).upsertEntry(LocalDate.of(2026, 5, 5), MealType.DINNER, "r1");
        assertThat(session.isInitialDone()).isTrue();
    }

    @Test
    void processChat_modificationWhenInitialDone_storesAsPending() {
        when(recipeRepository.count()).thenReturn(5L);
        WeeklyPlanSession session = new WeeklyPlanSession("session-1", WEEK_START);
        session.setInitialDone(true);
        when(sessionRepository.findById("session-1")).thenReturn(Optional.of(session));
        when(sessionRepository.save(any())).thenReturn(session);
        when(mealPlanService.getWeekPlan(WEEK_START)).thenReturn(List.of());

        List<MealSlotAssignment> assignments = List.of(
                new MealSlotAssignment("2026-05-05", "DINNER", "r1", "Risotto"));
        when(agent.chat(anyString(), anyString(), anyString()))
                .thenReturn(new WeeklyPlanAgentResult("Confirmation ?", List.of(), assignments, null));

        WeeklyPlanChatResponse response = service.processChat(buildRequest("Change le dîner de mardi"));

        verify(mealPlanService, never()).upsertEntry(any(), any(), any());
        assertThat(response.getProposedChanges()).hasSize(1);
        assertThat(response.getProposedChanges().get(0).getRecipeName()).isEqualTo("Risotto");
    }

    @Test
    void processChat_applyPendingAction_appliesPendingChanges() {
        when(recipeRepository.count()).thenReturn(5L);
        WeeklyPlanSession session = new WeeklyPlanSession("session-1", WEEK_START);
        session.setInitialDone(true);
        session.setPendingChanges("[{\"date\":\"2026-05-05\",\"mealType\":\"DINNER\",\"recipeId\":\"r1\",\"recipeName\":\"Risotto\"}]");
        when(sessionRepository.findById("session-1")).thenReturn(Optional.of(session));
        when(sessionRepository.save(any())).thenReturn(session);
        when(mealPlanService.getWeekPlan(WEEK_START)).thenReturn(List.of());
        when(agent.chat(anyString(), anyString(), anyString()))
                .thenReturn(new WeeklyPlanAgentResult("Modifications appliquées !", List.of(), List.of(), AgentAction.APPLY_PENDING));

        service.processChat(buildRequest("CONFIRM"));

        verify(mealPlanService).upsertEntry(LocalDate.of(2026, 5, 5), MealType.DINNER, "r1");
        assertThat(session.getPendingChanges()).isNull();
    }

    @Test
    void processChat_clearPendingAction_clearsPendingChanges() {
        when(recipeRepository.count()).thenReturn(5L);
        WeeklyPlanSession session = new WeeklyPlanSession("session-1", WEEK_START);
        session.setInitialDone(true);
        session.setPendingChanges("[{\"date\":\"2026-05-05\",\"mealType\":\"DINNER\",\"recipeId\":\"r1\",\"recipeName\":\"Risotto\"}]");
        when(sessionRepository.findById("session-1")).thenReturn(Optional.of(session));
        when(sessionRepository.save(any())).thenReturn(session);
        when(mealPlanService.getWeekPlan(WEEK_START)).thenReturn(List.of());
        when(agent.chat(anyString(), anyString(), anyString()))
                .thenReturn(new WeeklyPlanAgentResult("Modifications annulées.", List.of(), List.of(), AgentAction.CLEAR_PENDING));

        service.processChat(buildRequest("REJECT"));

        verify(mealPlanService, never()).upsertEntry(any(), any(), any());
        assertThat(session.getPendingChanges()).isNull();
    }

    @Test
    void processChat_enrichedMessageContainsSessionContext() {
        when(recipeRepository.count()).thenReturn(5L);
        WeeklyPlanSession session = new WeeklyPlanSession("session-1", WEEK_START);
        when(sessionRepository.findById("session-1"))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(session));
        when(sessionRepository.save(any())).thenReturn(session);
        when(mealPlanService.getWeekPlan(WEEK_START)).thenReturn(List.of());
        when(agent.chat(anyString(), anyString(), anyString()))
                .thenReturn(new WeeklyPlanAgentResult("Ok", List.of(), List.of(), null));

        service.processChat(buildRequest("Planifie"));

        verify(agent).chat(eq("session-1"), argThat(msg ->
                msg.contains("weekStart: 2026-05-04") &&
                msg.contains("initialDone: false")), anyString());
    }

    @Test
    void processChat_contextContainsCurrentPlan() {
        when(recipeRepository.count()).thenReturn(5L);
        WeeklyPlanSession session = new WeeklyPlanSession("session-1", WEEK_START);
        when(sessionRepository.findById("session-1"))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(session));
        when(sessionRepository.save(any())).thenReturn(session);

        MealPlanEntry entry = new MealPlanEntry();
        entry.setEntryDate(WEEK_START);
        entry.setMealType(MealType.LUNCH);
        entry.setRecipeNameSnapshot("Salade niçoise");
        entry.setRecipeIdSnapshot("abc123");
        when(mealPlanService.getWeekPlan(WEEK_START)).thenReturn(List.of(entry));
        when(agent.chat(anyString(), anyString(), anyString()))
                .thenReturn(new WeeklyPlanAgentResult("Ok", List.of(), List.of(), null));

        service.processChat(buildRequest("Planifie"));

        verify(agent).chat(eq("session-1"), argThat(msg ->
                msg.contains("Salade niçoise") && msg.contains("abc123")), anyString());
    }

    @Test
    void processChat_doesNotDumpRecipeListsIntoContext() {
        // Favorites/discovery recipes reach the LLM only through the bounded candidate draw
        // (RecipeCandidateSelector), never as full lists whose size grows with the user's curation.
        when(recipeRepository.count()).thenReturn(5L);
        WeeklyPlanSession session = new WeeklyPlanSession("session-1", WEEK_START);
        when(sessionRepository.findById("session-1"))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(session));
        when(sessionRepository.save(any())).thenReturn(session);
        when(mealPlanService.getWeekPlan(WEEK_START)).thenReturn(List.of());
        when(agent.chat(anyString(), anyString(), anyString()))
                .thenReturn(new WeeklyPlanAgentResult("Ok", List.of(), List.of(), null));

        service.processChat(buildRequest("Planifie ma semaine"));

        verify(agent).chat(eq("session-1"), argThat(msg ->
                !msg.contains("Recettes favorites") &&
                !msg.contains("Recettes à découvrir") &&
                !msg.contains("Recettes à exclure")), anyString());
        verify(recipeListService, never()).getSettings(RecipeListRole.FAVORITES);
        verify(recipeListService, never()).getSettings(RecipeListRole.DISCOVERY);
        verify(recipeListService, never()).getRecipesForRole(any());
    }

    @Test
    void processChat_rejectedRecipeInAssignments_isFilteredOutAndNotedInReply() {
        when(recipeRepository.count()).thenReturn(5L);
        WeeklyPlanSession session = new WeeklyPlanSession("session-1", WEEK_START);
        when(sessionRepository.findById("session-1"))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(session));
        when(sessionRepository.save(any())).thenReturn(session);
        when(mealPlanService.getWeekPlan(WEEK_START)).thenReturn(List.of());
        when(recipeListService.getRejectedRecipeIds()).thenReturn(Set.of("bad-recipe"));

        RecipeListSettings rejectedSettings = new RecipeListSettings(RecipeListRole.REJECTED);
        rejectedSettings.setDisplayLabel("À éviter");
        when(recipeListService.getSettings(RecipeListRole.REJECTED)).thenReturn(rejectedSettings);

        List<MealSlotAssignment> assignments = List.of(
                new MealSlotAssignment("2026-05-05", "DINNER", "bad-recipe", "Recette à éviter"),
                new MealSlotAssignment("2026-05-06", "DINNER", "good-recipe", "Recette ok"));
        when(agent.chat(anyString(), anyString(), anyString()))
                .thenReturn(new WeeklyPlanAgentResult("Menu généré !", List.of(), assignments, null));

        WeeklyPlanChatResponse response = service.processChat(buildRequest("Planifie ma semaine"));

        verify(mealPlanService, never()).upsertEntry(LocalDate.of(2026, 5, 5), MealType.DINNER, "bad-recipe");
        verify(mealPlanService).upsertEntry(LocalDate.of(2026, 5, 6), MealType.DINNER, "good-recipe");
        assertThat(response.getReply()).contains("exclue");
        assertThat(response.getReply()).contains("À éviter");
    }

    @Test
    void processChat_passesSelectedCandidatesInContext_andRawUserMessage() {
        WeeklyPlanSession session = stubNewSession();
        when(candidateSelector.select(any())).thenReturn(List.of(
                new RecipeCandidate(recipe("c1", "Curry de lentilles"), RecipeListRole.FAVORITES, false, false)));
        stubAgentReply(List.of());

        service.processChat(buildRequest("Génère mon menu."));

        verify(agent).chat(eq("session-1"), argThat(context ->
                context.contains("[Planning courant") &&
                context.contains("[Recettes candidates]") &&
                context.contains("id: c1 | Curry de lentilles") &&
                context.contains("[favorite]")), eq("Génère mon menu."));
        assertThat(session.isInitialDone()).isFalse();
    }

    @Test
    void processChat_initialGeneration_requestsFullCandidatePool_excludingRecipesAlreadyInTheWeek() {
        stubNewSession();
        MealPlanEntry fixed = new MealPlanEntry();
        fixed.setEntryDate(WEEK_START);
        fixed.setMealType(MealType.LUNCH);
        fixed.setRecipeNameSnapshot("Salade");
        fixed.setRecipeIdSnapshot("fixed-1");
        when(mealPlanService.getWeekPlan(WEEK_START)).thenReturn(List.of(fixed));
        stubAgentReply(List.of());

        service.processChat(buildRequest("Génère mon menu."));

        CandidateRequest request = captureCandidateRequest();
        assertThat(request.count()).isEqualTo(40);
        assertThat(request.weekStart()).isEqualTo(WEEK_START);
        assertThat(request.excludedIds()).containsExactly("fixed-1");
        assertThat(request.alreadyProposedIds()).isEmpty();
        assertThat(request.hasSemanticQuery()).isFalse();
    }

    @Test
    void processChat_modification_requestsSmallerPool_excludingRecipesAlreadyProposedInSession() {
        WeeklyPlanSession session = new WeeklyPlanSession("session-1", WEEK_START);
        session.setInitialDone(true);
        session.setProposedRecipeIds("[\"r1\",\"r2\"]");
        when(sessionRepository.findById("session-1")).thenReturn(Optional.of(session));
        when(sessionRepository.save(any())).thenReturn(session);
        when(mealPlanService.getWeekPlan(WEEK_START)).thenReturn(List.of());
        stubAgentReply(List.of());

        service.processChat(buildRequest("Proposer autre chose"));

        CandidateRequest request = captureCandidateRequest();
        assertThat(request.count()).isEqualTo(20);
        assertThat(request.alreadyProposedIds()).containsExactlyInAnyOrder("r1", "r2");
    }

    @Test
    void processChat_remembersProposedRecipes_exceptRejectedOnes() {
        WeeklyPlanSession session = new WeeklyPlanSession("session-1", WEEK_START);
        session.setInitialDone(true);
        session.setProposedRecipeIds("[\"r1\"]");
        when(sessionRepository.findById("session-1")).thenReturn(Optional.of(session));
        when(sessionRepository.save(any())).thenReturn(session);
        when(mealPlanService.getWeekPlan(WEEK_START)).thenReturn(List.of());
        when(recipeListService.getRejectedRecipeIds()).thenReturn(Set.of("bad"));
        RecipeListSettings rejectedSettings = new RecipeListSettings(RecipeListRole.REJECTED);
        rejectedSettings.setDisplayLabel("À éviter");
        when(recipeListService.getSettings(RecipeListRole.REJECTED)).thenReturn(rejectedSettings);
        stubAgentReply(List.of(
                new MealSlotAssignment("2026-05-05", "DINNER", "r7", "Risotto"),
                new MealSlotAssignment("2026-05-06", "DINNER", "bad", "Recette à éviter")));
        when(candidateSelector.select(any())).thenReturn(List.of(candidate("r7", "Risotto"), candidate("bad", "Recette à éviter")));

        service.processChat(buildRequest("Change le dîner de mardi"));

        assertThat(service.deserializeIds(session.getProposedRecipeIds())).containsExactly("r1", "r7");
    }

    @Test
    void processChat_persistsConstraints_andUsesThemAsSemanticQuery() {
        stubNewSession();
        stubAgentReply(List.of());
        WeekConstraintsDto constraints = new WeekConstraintsDto()
                .priorityIngredients("saumon")
                .freeText("plutôt léger");

        service.processChat(buildRequest("Génère mon menu avec ces contraintes.").constraints(constraints));

        ArgumentCaptor<WeeklyPlanSession> saved = ArgumentCaptor.forClass(WeeklyPlanSession.class);
        verify(sessionRepository, atLeastOnce()).save(saved.capture());
        assertThat(saved.getAllValues().get(0).getConstraints()).contains("saumon").contains("plutôt léger");
        assertThat(captureCandidateRequest().semanticQuery()).isEqualTo("saumon. plutôt léger");
    }

    @Test
    void processChat_reusesStoredConstraintsOnLaterTurns() {
        WeeklyPlanSession session = new WeeklyPlanSession("session-1", WEEK_START);
        session.setInitialDone(true);
        session.setConstraints("{\"absenceDays\":[],\"priorityIngredients\":\"courgettes\","
                + "\"thermalConstraintDays\":[\"FRIDAY\"],\"freeText\":null}");
        when(sessionRepository.findById("session-1")).thenReturn(Optional.of(session));
        when(sessionRepository.save(any())).thenReturn(session);
        when(mealPlanService.getWeekPlan(WEEK_START)).thenReturn(List.of());
        stubAgentReply(List.of());

        service.processChat(buildRequest("Proposer autre chose"));

        assertThat(captureCandidateRequest().semanticQuery()).isEqualTo("courgettes");
        verify(agent).chat(eq("session-1"), argThat(msg ->
                msg.contains("Ingrédients prioritaires : courgettes") &&
                msg.contains("Jours sans four : FRIDAY")), anyString());
    }

    private WeeklyPlanSession stubNewSession() {
        when(recipeRepository.count()).thenReturn(5L);
        WeeklyPlanSession session = new WeeklyPlanSession("session-1", WEEK_START);
        when(sessionRepository.findById("session-1"))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(session));
        when(sessionRepository.save(any())).thenReturn(session);
        when(mealPlanService.getWeekPlan(WEEK_START)).thenReturn(List.of());
        return session;
    }

    private void stubAgentReply(List<MealSlotAssignment> assignments) {
        when(recipeRepository.count()).thenReturn(5L);
        when(agent.chat(anyString(), anyString(), anyString()))
                .thenReturn(new WeeklyPlanAgentResult("Ok", List.of(), assignments, null));
    }

    private CandidateRequest captureCandidateRequest() {
        ArgumentCaptor<CandidateRequest> captor = ArgumentCaptor.forClass(CandidateRequest.class);
        verify(candidateSelector).select(captor.capture());
        return captor.getValue();
    }

    // ── intent extraction ───────────────────────────────────────────────────────────────────

    @Test
    void processChat_freeMessage_extractsIntent_andUsesItForCandidateSelection() {
        WeeklyPlanSession session = new WeeklyPlanSession("session-1", WEEK_START);
        session.setInitialDone(true);
        when(sessionRepository.findById("session-1")).thenReturn(Optional.of(session));
        when(sessionRepository.save(any())).thenReturn(session);
        when(mealPlanService.getWeekPlan(WEEK_START)).thenReturn(List.of());
        stubAgentReply(List.of());
        when(intentAgent.extract("Plutôt du poisson mardi, et rien de plus de 30 minutes"))
                .thenReturn(new PlannerIntent("poisson", List.of(), 30));

        service.processChat(buildRequest("Plutôt du poisson mardi, et rien de plus de 30 minutes"));

        CandidateRequest request = captureCandidateRequest();
        assertThat(request.semanticQuery()).isEqualTo("poisson");
        assertThat(request.maxTotalMinutes()).isEqualTo(30);
    }

    @Test
    void processChat_uiCommands_doNotTriggerIntentExtraction() {
        stubNewSession();
        stubAgentReply(List.of());

        service.processChat(buildRequest("Génère mon menu."));
        service.processChat(buildRequest("CONFIRM"));
        service.processChat(buildRequest("reject"));

        verify(intentAgent, never()).extract(anyString());
    }

    @Test
    void processChat_constraintsRemarks_areExtractedOnce_andStoredOnSession() {
        stubNewSession();
        stubAgentReply(List.of());
        when(intentAgent.extract("Sans porc, envie de cuisine asiatique"))
                .thenReturn(new PlannerIntent("cuisine asiatique", List.of("porc"), null));

        service.processChat(buildRequest("Génère mon menu avec ces contraintes.")
                .constraints(new WeekConstraintsDto().priorityIngredients("saumon").freeText("Sans porc, envie de cuisine asiatique")));

        CandidateRequest request = captureCandidateRequest();
        assertThat(request.semanticQuery()).isEqualTo("saumon. cuisine asiatique");
        assertThat(request.excludedIngredients()).containsExactly("porc");
        ArgumentCaptor<WeeklyPlanSession> saved = ArgumentCaptor.forClass(WeeklyPlanSession.class);
        verify(sessionRepository, atLeastOnce()).save(saved.capture());
        assertThat(saved.getAllValues().get(0).getConstraints()).contains("\"excludedIngredients\":[\"porc\"]");
        verify(intentAgent, times(1)).extract(anyString());
    }

    @Test
    void processChat_exclusionStatedMidConversation_persistsForLaterTurns() {
        WeeklyPlanSession session = new WeeklyPlanSession("session-1", WEEK_START);
        session.setInitialDone(true);
        when(sessionRepository.findById("session-1")).thenReturn(Optional.of(session));
        when(sessionRepository.save(any())).thenReturn(session);
        when(mealPlanService.getWeekPlan(WEEK_START)).thenReturn(List.of());
        stubAgentReply(List.of());
        when(intentAgent.extract("Finalement pas de champignons"))
                .thenReturn(new PlannerIntent(null, List.of("champignon"), null));

        service.processChat(buildRequest("Finalement pas de champignons"));
        service.processChat(buildRequest("Proposer autre chose"));

        ArgumentCaptor<CandidateRequest> captor = ArgumentCaptor.forClass(CandidateRequest.class);
        verify(candidateSelector, times(2)).select(captor.capture());
        assertThat(captor.getAllValues()).allSatisfy(r -> assertThat(r.excludedIngredients()).containsExactly("champignon"));
    }

    @Test
    void processChat_intentExtractionFailure_doesNotBreakPlanning() {
        stubNewSession();
        stubAgentReply(List.of());
        when(intentAgent.extract(anyString())).thenThrow(new RuntimeException("LLM down"));

        WeeklyPlanChatResponse response = service.processChat(buildRequest("Génère mon menu avec ces contraintes.")
                .constraints(new WeekConstraintsDto().freeText("plutôt léger")));

        assertThat(response.getReply()).isEqualTo("Ok");
        // Without extraction, raw remarks still drive the semantic search.
        assertThat(captureCandidateRequest().semanticQuery()).isEqualTo("plutôt léger");
    }

    @Test
    void processChat_intentExtractionDisabled_neverCallsTheAgent() {
        service = newService(planner(false));
        stubNewSession();
        stubAgentReply(List.of());

        service.processChat(buildRequest("Je veux du poisson").constraints(new WeekConstraintsDto().freeText("léger")));

        verify(intentAgent, never()).extract(anyString());
    }

    // ── assignment validation ───────────────────────────────────────────────────────────────

    @Test
    void processChat_dropsAssignmentsOfRecipesThatWereNotOffered_andSaysSo() {
        WeeklyPlanSession session = stubNewSession();
        stubAgentReply(List.of(
                new MealSlotAssignment("2026-05-05", "DINNER", "r1", "Risotto"),
                new MealSlotAssignment("2026-05-06", "DINNER", "hallucinated-id", "Recette inventée")));

        WeeklyPlanChatResponse response = service.processChat(buildRequest("Génère mon menu."));

        verify(mealPlanService).upsertEntry(LocalDate.of(2026, 5, 5), MealType.DINNER, "r1");
        verify(mealPlanService, never()).upsertEntry(any(), any(), eq("hallucinated-id"));
        assertThat(response.getReply()).contains("1 proposition(s) ignorée(s)");
        assertThat(session.isInitialDone()).isTrue();
    }

    @Test
    void validateAssignments_keepsRecipesAlreadyInTheWeek_soTheyCanBeMoved() {
        MealPlanEntry entry = new MealPlanEntry();
        entry.setEntryDate(WEEK_START);
        entry.setMealType(MealType.LUNCH);
        entry.setRecipeNameSnapshot("Salade niçoise");
        entry.setRecipeIdSnapshot("in-week");

        List<MealSlotAssignment> valid = service.validateAssignments(
                List.of(new MealSlotAssignment("2026-05-06", "DINNER", "in-week", "Salade")),
                List.of(), List.of(entry), WEEK_START);

        assertThat(valid).containsExactly(new MealSlotAssignment("2026-05-06", "DINNER", "in-week", "Salade niçoise"));
    }

    @Test
    void validateAssignments_rejectsDuplicatesOutOfWeekDatesAndInvalidMealTypes_andFixesNames() {
        List<MealSlotAssignment> valid = service.validateAssignments(List.of(
                        new MealSlotAssignment("2026-05-05", "dinner", "r1", "Nom inventé"),
                        new MealSlotAssignment("2026-05-06", "LUNCH", "r1", "Risotto"),        // same recipe twice
                        new MealSlotAssignment("2026-05-05", "DINNER", "r7", "Risotto"),       // same slot twice
                        new MealSlotAssignment("2026-05-11", "LUNCH", "good-recipe", "Ok"),   // next week
                        new MealSlotAssignment("pas une date", "LUNCH", "good-recipe", "Ok"),
                        new MealSlotAssignment("2026-05-07", "BRUNCH", "good-recipe", "Ok"),
                        new MealSlotAssignment("2026-05-08", null, "good-recipe", "Ok"),
                        new MealSlotAssignment("2026-05-10", "LUNCH", "good-recipe", "Ok")),  // Sunday: in week
                DEFAULT_CANDIDATES, List.of(), WEEK_START);

        assertThat(valid).containsExactly(
                new MealSlotAssignment("2026-05-05", "DINNER", "r1", "Risotto"),
                new MealSlotAssignment("2026-05-10", "LUNCH", "good-recipe", "Recette ok"));
    }

    @Test
    void parseMealType_acceptsTheFrenchLabelsCopiedFromTheContext() {
        assertThat(WeeklyMealPlanService.parseMealType("Déjeuner")).isEqualTo(MealType.LUNCH);
        assertThat(WeeklyMealPlanService.parseMealType("dîner")).isEqualTo(MealType.DINNER);
        assertThat(WeeklyMealPlanService.parseMealType(" lunch ")).isEqualTo(MealType.LUNCH);
        assertThat(WeeklyMealPlanService.parseMealType("BRUNCH")).isNull();
        assertThat(WeeklyMealPlanService.parseMealType(null)).isNull();
    }

    @Test
    void processChat_confirmWithPendingChanges_appliesThemWithoutCallingTheLlm() {
        when(recipeRepository.count()).thenReturn(5L);
        WeeklyPlanSession session = new WeeklyPlanSession("session-1", WEEK_START);
        session.setInitialDone(true);
        session.setPendingChanges("[{\"date\":\"2026-05-07\",\"mealType\":\"DINNER\",\"recipeId\":\"r7\",\"recipeName\":\"Risotto\"}]");
        when(sessionRepository.findById("session-1")).thenReturn(Optional.of(session));

        WeeklyPlanChatResponse response = service.processChat(buildRequest("CONFIRM"));

        verify(mealPlanService).upsertEntry(LocalDate.of(2026, 5, 7), MealType.DINNER, "r7");
        assertThat(session.getPendingChanges()).isNull();
        assertThat(response.getProposedChanges()).isNullOrEmpty();
        verifyNoInteractions(agent, intentAgent, candidateSelector);
    }

    @Test
    void processChat_rejectWithPendingChanges_clearsThemWithoutCallingTheLlm() {
        when(recipeRepository.count()).thenReturn(5L);
        WeeklyPlanSession session = new WeeklyPlanSession("session-1", WEEK_START);
        session.setInitialDone(true);
        session.setPendingChanges("[{\"date\":\"2026-05-07\",\"mealType\":\"DINNER\",\"recipeId\":\"r7\",\"recipeName\":\"Risotto\"}]");
        when(sessionRepository.findById("session-1")).thenReturn(Optional.of(session));

        service.processChat(buildRequest("reject"));

        assertThat(session.getPendingChanges()).isNull();
        verify(mealPlanService, never()).upsertEntry(any(), any(), any());
        verifyNoInteractions(agent);
    }

    @Test
    void processChat_confirmWithoutPendingChanges_goesToTheLlm() {
        stubNewSession();
        stubAgentReply(List.of());

        service.processChat(buildRequest("CONFIRM"));

        verify(agent).chat(eq("session-1"), anyString(), eq("CONFIRM"));
    }

    private static RecipeCandidate candidate(String id, String name) {
        return new RecipeCandidate(recipe(id, name), null, false, false);
    }

    private static Recipe recipe(String id, String name) {
        Recipe recipe = new Recipe(id);
        recipe.setName(name);
        return recipe;
    }

    private WeeklyPlanChatRequest buildRequest(String message) {
        return new WeeklyPlanChatRequest()
                .sessionId("session-1")
                .weekStart(WEEK_START)
                .message(message);
    }
}
