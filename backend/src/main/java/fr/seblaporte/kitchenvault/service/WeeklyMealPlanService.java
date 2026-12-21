package fr.seblaporte.kitchenvault.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import fr.seblaporte.kitchenvault.ai.agent.PlannerIntent;
import fr.seblaporte.kitchenvault.ai.agent.PlannerIntentAgent;
import fr.seblaporte.kitchenvault.ai.agent.WeeklyMealPlanAgent;
import fr.seblaporte.kitchenvault.ai.agent.WeeklyPlanAgentResult;
import fr.seblaporte.kitchenvault.ai.agent.WeeklyPlanAgentResult.AgentAction;
import fr.seblaporte.kitchenvault.ai.agent.WeeklyPlanAgentResult.MealSlotAssignment;
import fr.seblaporte.kitchenvault.ai.planner.CandidateRequest;
import fr.seblaporte.kitchenvault.ai.planner.IngredientMatcher;
import fr.seblaporte.kitchenvault.ai.planner.PlannerConstraints;
import fr.seblaporte.kitchenvault.ai.planner.RecipeCandidate;
import fr.seblaporte.kitchenvault.ai.planner.RecipeCandidateFormatter;
import fr.seblaporte.kitchenvault.ai.planner.RecipeCandidateSelector;
import fr.seblaporte.kitchenvault.config.AiProperties;
import fr.seblaporte.kitchenvault.entity.MealPlanEntry;
import fr.seblaporte.kitchenvault.entity.MealType;
import fr.seblaporte.kitchenvault.entity.RecipeListRole;
import fr.seblaporte.kitchenvault.entity.WeeklyPlanSession;
import fr.seblaporte.kitchenvault.generated.model.PendingMealChangeDto;
import fr.seblaporte.kitchenvault.generated.model.QuickActionDto;
import fr.seblaporte.kitchenvault.generated.model.WeeklyPlanChatRequest;
import fr.seblaporte.kitchenvault.generated.model.WeeklyPlanChatResponse;
import fr.seblaporte.kitchenvault.repository.RecipeRepository;
import fr.seblaporte.kitchenvault.repository.WeeklyPlanSessionRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;

import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@Service
public class WeeklyMealPlanService {

    private static final Logger log = LoggerFactory.getLogger(WeeklyMealPlanService.class);

    static final String CANDIDATES_MARKER = "[Recettes candidates]";

    /**
     * Messages émis par l'interface elle-même (lancement, confirmation, refus) : ils ne portent
     * aucune envie culinaire, inutile de payer un appel d'extraction d'intention.
     */
    private static final Set<String> COMMAND_MESSAGES = Set.of(
            "génère mon menu.", "génère mon menu avec ces contraintes.", "confirm", "reject");

    private final WeeklyMealPlanAgent agent;
    private final WeeklyPlanSessionRepository sessionRepository;
    private final MealPlanService mealPlanService;
    private final RecipeRepository recipeRepository;
    private final RecipeListService recipeListService;
    private final RecipeCandidateSelector candidateSelector;
    private final PlannerIntentAgent intentAgent;
    private final AiProperties.PlannerProperties plannerProperties;
    private final TransactionOperations transactions;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public WeeklyMealPlanService(WeeklyMealPlanAgent agent,
                                 WeeklyPlanSessionRepository sessionRepository,
                                 MealPlanService mealPlanService,
                                 RecipeRepository recipeRepository,
                                 RecipeListService recipeListService,
                                 RecipeCandidateSelector candidateSelector,
                                 PlannerIntentAgent intentAgent,
                                 AiProperties aiProperties,
                                 TransactionOperations transactions) {
        this.agent = agent;
        this.sessionRepository = sessionRepository;
        this.mealPlanService = mealPlanService;
        this.recipeRepository = recipeRepository;
        this.recipeListService = recipeListService;
        this.candidateSelector = candidateSelector;
        this.intentAgent = intentAgent;
        this.plannerProperties = aiProperties.planner();
        this.transactions = transactions;
    }

    /**
     * Un tour de conversation, en trois temps pour ne jamais tenir de connexion JDBC pendant un
     * appel LLM (plusieurs secondes chacun) : extraction d'intention hors transaction, préparation
     * courte (session, planning, candidates), planification LLM hors transaction, puis application
     * du résultat dans une seconde transaction.
     */
    public WeeklyPlanChatResponse processChat(WeeklyPlanChatRequest request) {
        if (recipeRepository.count() == 0) {
            throw new EmptyRecipeBaseException(
                    "Vous n'avez pas encore de recettes dans votre base. Ajoutez des recettes pour utiliser la planification IA.");
        }

        // Confirming or rejecting pending changes needs no LLM: done in code, deterministically.
        String command = request.getMessage() == null ? "" : request.getMessage().strip().toLowerCase(Locale.ROOT);
        if (command.equals("confirm") || command.equals("reject")) {
            WeeklyPlanChatResponse resolved = transactions.execute(status ->
                    resolvePendingChanges(request.getSessionId(), command.equals("confirm")));
            if (resolved != null) {
                return resolved;
            }
        }

        PlannerConstraints requestConstraints = PlannerConstraints.from(request.getConstraints());
        // Extracted once per session (constraints are only sent on the first turn): the free-text
        // remarks don't change afterwards.
        PlannerIntent requestIntent = requestConstraints != null ? extractIntent(requestConstraints.intentSource()) : null;
        PlannerIntent turnIntent = isCommand(request.getMessage()) ? null : extractIntent(request.getMessage());

        TurnPreparation turn = transactions.execute(status ->
                prepareTurn(request, requestConstraints, requestIntent, turnIntent));

        WeeklyPlanAgentResult result;
        try {
            result = agent.chat(request.getSessionId(), turn.context(), request.getMessage());
        } catch (Exception e) {
            log.error("Weekly meal plan agent error for session {}: {}", request.getSessionId(), e.getMessage(), e);
            throw e;
        }

        return transactions.execute(status -> applyResult(request, turn, result));
    }

    /**
     * Applies (CONFIRM) or discards (REJECT) the pending changes of the session; {@code null} when
     * there are none, the message then goes to the LLM like any other.
     */
    private WeeklyPlanChatResponse resolvePendingChanges(String sessionId, boolean confirm) {
        WeeklyPlanSession session = sessionRepository.findById(sessionId).orElse(null);
        if (session == null || deserializePending(session.getPendingChanges()).isEmpty()) {
            return null;
        }
        if (confirm) {
            applyPendingChanges(session);
            return new WeeklyPlanChatResponse().reply("✅ C'est noté, le planning est mis à jour.");
        }
        session.setPendingChanges(null);
        session.setLastActiveAt(Instant.now());
        sessionRepository.save(session);
        return new WeeklyPlanChatResponse()
                .reply("D'accord, je garde le planning actuel. Que souhaitez-vous changer ?")
                .quickActions(List.of(new QuickActionDto().label("Proposer autre chose").action("Proposer autre chose")));
    }

    /** What the planning call needs, prepared in a short transaction. */
    private record TurnPreparation(List<MealPlanEntry> currentPlan, List<RecipeCandidate> candidates, String context) {}

    private TurnPreparation prepareTurn(WeeklyPlanChatRequest request, PlannerConstraints requestConstraints,
                                        PlannerIntent requestIntent, PlannerIntent turnIntent) {
        WeeklyPlanSession session = sessionRepository.findById(request.getSessionId())
                .orElseGet(() -> new WeeklyPlanSession(request.getSessionId(), request.getWeekStart()));
        session.setLastActiveAt(Instant.now());
        if (requestConstraints != null) {
            session.setConstraints(serialize(requestConstraints.withIntent(requestIntent)));
        }
        sessionRepository.save(session);
        PlannerConstraints constraints = deserializeConstraints(session.getConstraints());

        PlannerIntent baseIntent = constraints != null && constraints.intent() != null ? constraints.intent() : PlannerIntent.EMPTY;
        PlannerIntent intent = baseIntent.mergedWith(turnIntent);
        if (turnIntent != null && (!turnIntent.excludedIngredients().isEmpty() || turnIntent.maxTotalMinutes() != null)) {
            // Refusals and time limits stated mid-conversation hold for the rest of the session;
            // a desire only drives the current turn.
            PlannerIntent persistent = new PlannerIntent(baseIntent.desire(), intent.excludedIngredients(), intent.maxTotalMinutes());
            constraints = (constraints != null ? constraints : new PlannerConstraints(List.of(), null, List.of(), null))
                    .withIntent(persistent);
            session.setConstraints(serialize(constraints));
            sessionRepository.save(session);
        }

        List<MealPlanEntry> currentPlan = mealPlanService.getWeekPlan(request.getWeekStart());
        List<RecipeCandidate> candidates = selectCandidates(request, session, constraints, intent, turnIntent, currentPlan);
        // Formatted here: candidate lines read lazy associations (categories, ingredients).
        String context = buildContext(request, session, constraints, currentPlan, candidates);
        return new TurnPreparation(currentPlan, candidates, context);
    }

    private WeeklyPlanChatResponse applyResult(WeeklyPlanChatRequest request, TurnPreparation turn,
                                               WeeklyPlanAgentResult result) {
        List<MealPlanEntry> currentPlan = turn.currentPlan();
        List<RecipeCandidate> candidates = turn.candidates();
        // Fresh state: the preparation transaction is over.
        WeeklyPlanSession session = sessionRepository.findById(request.getSessionId()).orElseThrow();

        // Process action on pending changes
        if (result.action() == AgentAction.APPLY_PENDING) {
            applyPendingChanges(session);
            session = sessionRepository.findById(request.getSessionId()).orElseThrow();
        } else if (result.action() == AgentAction.CLEAR_PENDING) {
            session.setPendingChanges(null);
            session.setLastActiveAt(Instant.now());
            sessionRepository.save(session);
        }

        // Process meal assignments
        List<MealSlotAssignment> assignments = result.mealAssignments() != null
                ? result.mealAssignments() : List.of();

        // Filtrage strict et déterministe : une recette du rôle REJECTED ne doit jamais être
        // appliquée, même si le LLM l'a proposée malgré l'instruction du prompt.
        Set<String> rejectedRecipeIds = recipeListService.getRejectedRecipeIds();
        int excludedCount = 0;
        if (!rejectedRecipeIds.isEmpty() && !assignments.isEmpty()) {
            int before = assignments.size();
            assignments = assignments.stream()
                    .filter(a -> !rejectedRecipeIds.contains(a.recipeId()))
                    .toList();
            excludedCount = before - assignments.size();
            if (excludedCount > 0) {
                log.info("Excluded {} rejected-list recipe(s) from meal assignments for session {}",
                        excludedCount, request.getSessionId());
            }
        }

        // The LLM may only place recipes it was offered this turn (or move ones already in the
        // week): anything else is a hallucinated or stale id and is dropped, never applied.
        int assignmentCountBeforeValidation = assignments.size();
        assignments = validateAssignments(assignments, candidates, currentPlan, request.getWeekStart());
        int invalidCount = assignmentCountBeforeValidation - assignments.size();
        if (invalidCount > 0) {
            log.warn("Dropped {} invalid meal assignment(s) (unknown recipe, duplicate or slot outside the week) for session {}",
                    invalidCount, request.getSessionId());
        }

        if (!assignments.isEmpty()) {
            rememberProposedRecipes(session, assignments);
            if (!session.isInitialDone()) {
                assignments.forEach(a -> {
                    try {
                        mealPlanService.upsertEntry(
                                LocalDate.parse(a.date()),
                                MealType.valueOf(a.mealType().toUpperCase()),
                                a.recipeId());
                    } catch (Exception e) {
                        log.warn("Failed to apply meal assignment {}/{}/{}: {}", a.date(), a.mealType(), a.recipeId(), e.getMessage());
                    }
                });
                session.setInitialDone(true);
                session.setLastActiveAt(Instant.now());
                sessionRepository.save(session);
            } else {
                storePendingChanges(session, assignments);
                session = sessionRepository.findById(request.getSessionId()).orElseThrow();
            }
        }

        // Build response
        List<Map<String, Object>> rawPending = deserializePending(session.getPendingChanges());
        List<PendingMealChangeDto> pendingDtos = rawPending.stream()
                .map(this::toPendingMealChangeDto)
                .toList();

        List<QuickActionDto> quickActionDtos = result.quickActions() == null ? List.of() :
                result.quickActions().stream()
                        .map(qa -> new QuickActionDto().label(qa.label()).action(qa.action()))
                        .toList();

        String reply = result.reply() != null ? result.reply().replace("\\n", "\n") : "";
        if (excludedCount > 0) {
            String rejectedLabel = recipeListService.getSettings(RecipeListRole.REJECTED).getDisplayLabel();
            reply += "\n\n⚠️ " + excludedCount + " recette(s) exclue(s) automatiquement (liste « " + rejectedLabel + " »).";
        }
        if (invalidCount > 0) {
            reply += "\n\n⚠️ " + invalidCount + " proposition(s) ignorée(s) : recette inconnue, en double ou créneau hors de la semaine.";
        }

        return new WeeklyPlanChatResponse()
                .reply(reply)
                .proposedChanges(pendingDtos.isEmpty() ? null : pendingDtos)
                .quickActions(quickActionDtos.isEmpty() ? null : quickActionDtos);
    }

    private boolean isCommand(String message) {
        return message == null || message.isBlank()
                || COMMAND_MESSAGES.contains(message.strip().toLowerCase(Locale.ROOT));
    }

    /**
     * Structured intent from free text, or {@code null} when there is nothing to analyse, the
     * feature is disabled or the call fails — planning must never fail because of it.
     */
    private PlannerIntent extractIntent(String text) {
        if (!plannerProperties.intentExtractionEnabled() || text == null || text.isBlank()) {
            return null;
        }
        try {
            return intentAgent.extract(text);
        } catch (RuntimeException e) {
            log.warn("Planner intent extraction failed, continuing without it: {}", e.getMessage());
            return null;
        }
    }

    private String semanticQuery(PlannerConstraints constraints, PlannerIntent turnIntent) {
        // A desire expressed in the current message takes precedence for this turn; otherwise
        // fall back on the session's constraints (priority ingredients + extracted remarks).
        String base = constraints != null ? constraints.semanticQuery() : "";
        if (turnIntent != null && turnIntent.desire() != null) {
            String priority = constraints != null && constraints.priorityIngredients() != null
                    ? constraints.priorityIngredients().strip() : "";
            return priority.isBlank() ? turnIntent.desire() : priority + ". " + turnIntent.desire();
        }
        return base;
    }

    List<MealSlotAssignment> validateAssignments(List<MealSlotAssignment> assignments, List<RecipeCandidate> candidates,
                                                 List<MealPlanEntry> currentPlan, LocalDate weekStart) {
        Map<String, String> knownNames = new HashMap<>();
        currentPlan.forEach(e -> knownNames.put(e.getRecipeIdSnapshot(), e.getRecipeNameSnapshot()));
        candidates.forEach(c -> knownNames.put(c.id(), c.recipe().getName()));

        Set<String> seenRecipes = new HashSet<>();
        Set<String> seenSlots = new HashSet<>();
        List<MealSlotAssignment> valid = new ArrayList<>();
        for (MealSlotAssignment a : assignments) {
            String name = a.recipeId() != null ? knownNames.get(a.recipeId()) : null;
            LocalDate date = parseDate(a.date());
            MealType mealType = parseMealType(a.mealType());
            boolean inWeek = date != null && !date.isBefore(weekStart) && !date.isAfter(weekStart.plusDays(6));
            String rejection = name == null ? "recipe not offered this turn"
                    : !inWeek ? "date outside the week"
                    : mealType == null ? "unknown meal type"
                    : !seenRecipes.add(a.recipeId()) ? "recipe placed twice"
                    : !seenSlots.add(date + "/" + mealType) ? "slot filled twice"
                    : null;
            if (rejection != null) {
                log.debug("Dropped meal assignment {}: {}", a, rejection);
                continue;
            }
            // Trust our own name for the recipe, not the one the LLM wrote.
            valid.add(new MealSlotAssignment(date.toString(), mealType.name(), a.recipeId(), name));
        }
        return valid;
    }

    private static LocalDate parseDate(String value) {
        try {
            return value == null ? null : LocalDate.parse(value);
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    /** LUNCH or DINNER; the French labels the LLM sometimes copies from the context are accepted too. */
    static MealType parseMealType(String value) {
        if (value == null) {
            return null;
        }
        return switch (IngredientMatcher.normalize(value)) {
            case "lunch", "dejeuner" -> MealType.LUNCH;
            case "dinner", "diner" -> MealType.DINNER;
            default -> null;
        };
    }

    private List<RecipeCandidate> selectCandidates(WeeklyPlanChatRequest request, WeeklyPlanSession session,
                                                   PlannerConstraints constraints, PlannerIntent intent,
                                                   PlannerIntent turnIntent, List<MealPlanEntry> currentPlan) {
        // Recipes already in the week are never re-proposed (no duplicate within a week);
        // recipes already proposed in this conversation are only re-proposed as a last resort,
        // which is what makes "Proposer autre chose" actually propose something else.
        Set<String> weekRecipeIds = currentPlan.stream()
                .map(MealPlanEntry::getRecipeIdSnapshot)
                .collect(Collectors.toSet());
        int count = session.isInitialDone()
                ? plannerProperties.modificationCandidateCount()
                : plannerProperties.candidateCount();
        return candidateSelector.select(new CandidateRequest(
                request.getWeekStart(),
                weekRecipeIds,
                deserializeIds(session.getProposedRecipeIds()),
                semanticQuery(constraints, turnIntent),
                intent.excludedIngredients(),
                intent.maxTotalMinutes(),
                count));
    }

    private void rememberProposedRecipes(WeeklyPlanSession session, List<MealSlotAssignment> assignments) {
        Set<String> proposed = new LinkedHashSet<>(deserializeIds(session.getProposedRecipeIds()));
        assignments.stream().map(MealSlotAssignment::recipeId).forEach(proposed::add);
        session.setProposedRecipeIds(serialize(proposed));
        sessionRepository.save(session);
    }

    /**
     * Contexte du tour, passé dans le message système de l'agent : la mémoire de conversation
     * n'en garde que la dernière version (jamais d'anciennes listes de candidates).
     */
    private String buildContext(WeeklyPlanChatRequest request, WeeklyPlanSession session,
                                PlannerConstraints constraints, List<MealPlanEntry> currentPlan,
                                List<RecipeCandidate> candidates) {
        StringBuilder sb = new StringBuilder();
        sb.append("[Contexte de session]\n");
        sb.append("weekStart: ").append(request.getWeekStart()).append("\n");
        sb.append("initialDone: ").append(session.isInitialDone()).append("\n\n");

        sb.append("[Planning courant — semaine du ").append(request.getWeekStart()).append("]\n");
        for (int i = 0; i < 7; i++) {
            LocalDate date = request.getWeekStart().plusDays(i);
            String lunch = findSlot(currentPlan, date, MealType.LUNCH);
            String dinner = findSlot(currentPlan, date, MealType.DINNER);
            sb.append(date.getDayOfWeek()).append(" ").append(date)
                    .append(" | LUNCH: ").append(lunch)
                    .append(" | DINNER: ").append(dinner).append("\n");
        }
        sb.append("\n");

        String constraintsSection = constraints != null ? constraints.toPromptSection() : "";
        if (!constraintsSection.isBlank()) {
            sb.append("[Contraintes de la semaine]\n").append(constraintsSection).append("\n");
        }

        // Candidates are chosen in code (RecipeCandidateSelector): rejected-list exclusion,
        // rotation over recently planned recipes, session memory and weighted random draw.
        // The LLM only arranges them into the week — it must not pick anything else.
        sb.append(CANDIDATES_MARKER).append("\n");
        sb.append(RecipeCandidateFormatter.format(candidates));
        return sb.toString();
    }

    private String findSlot(List<MealPlanEntry> plan, LocalDate date, MealType mealType) {
        return plan.stream()
                .filter(e -> e.getEntryDate().equals(date) && e.getMealType() == mealType)
                .findFirst()
                .map(e -> e.getRecipeNameSnapshot() + " (id: " + e.getRecipeIdSnapshot() + ")")
                .orElse("(vide)");
    }

    private void applyPendingChanges(WeeklyPlanSession session) {
        List<Map<String, Object>> pending = deserializePending(session.getPendingChanges());
        for (Map<String, Object> change : pending) {
            try {
                mealPlanService.upsertEntry(
                        LocalDate.parse((String) change.get("date")),
                        MealType.valueOf(((String) change.get("mealType")).toUpperCase()),
                        (String) change.get("recipeId"));
            } catch (Exception e) {
                log.warn("Failed to apply pending change {}: {}", change, e.getMessage());
            }
        }
        session.setPendingChanges(null);
        session.setLastActiveAt(Instant.now());
        sessionRepository.save(session);
    }

    private void storePendingChanges(WeeklyPlanSession session, List<MealSlotAssignment> assignments) {
        List<Map<String, Object>> pending = new ArrayList<>();
        for (MealSlotAssignment a : assignments) {
            Map<String, Object> change = new LinkedHashMap<>();
            change.put("date", a.date());
            change.put("mealType", a.mealType());
            change.put("recipeId", a.recipeId());
            change.put("recipeName", a.recipeName());
            // previousRecipeName not available from LLM assignment — omit
            pending.add(change);
        }
        try {
            session.setPendingChanges(objectMapper.writeValueAsString(pending));
        } catch (JsonProcessingException e) {
            log.error("Failed to serialize pending changes", e);
        }
        session.setLastActiveAt(Instant.now());
        sessionRepository.save(session);
    }

    private String serialize(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize weekly plan session state", e);
        }
    }

    Set<String> deserializeIds(String json) {
        if (json == null || json.isBlank()) {
            return Set.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<LinkedHashSet<String>>() {});
        } catch (JsonProcessingException e) {
            log.error("Failed to deserialize proposed recipe ids", e);
            return Set.of();
        }
    }

    PlannerConstraints deserializeConstraints(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(json, PlannerConstraints.class);
        } catch (JsonProcessingException e) {
            log.error("Failed to deserialize planner constraints", e);
            return null;
        }
    }

    List<Map<String, Object>> deserializePending(String json) {
        if (json == null || json.isBlank()) {
            return new ArrayList<>();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<List<Map<String, Object>>>() {});
        } catch (JsonProcessingException e) {
            log.error("Failed to deserialize pending changes", e);
            return new ArrayList<>();
        }
    }

    private PendingMealChangeDto toPendingMealChangeDto(Map<String, Object> raw) {
        PendingMealChangeDto dto = new PendingMealChangeDto();
        dto.setDate(java.time.LocalDate.parse((String) raw.get("date")));
        dto.setMealType(fr.seblaporte.kitchenvault.generated.model.MealType.valueOf(((String) raw.get("mealType")).toUpperCase()));
        dto.setRecipeId((String) raw.get("recipeId"));
        dto.setRecipeName((String) raw.get("recipeName"));
        dto.setPreviousRecipeName((String) raw.get("previousRecipeName"));
        return dto;
    }

    public static class EmptyRecipeBaseException extends RuntimeException {
        public EmptyRecipeBaseException(String message) {
            super(message);
        }
    }
}
