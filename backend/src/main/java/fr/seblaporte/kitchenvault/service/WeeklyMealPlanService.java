package fr.seblaporte.kitchenvault.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import fr.seblaporte.kitchenvault.ai.agent.WeeklyMealPlanAgent;
import fr.seblaporte.kitchenvault.ai.agent.WeeklyPlanAgentResult;
import fr.seblaporte.kitchenvault.ai.agent.WeeklyPlanAgentResult.AgentAction;
import fr.seblaporte.kitchenvault.ai.agent.WeeklyPlanAgentResult.MealSlotAssignment;
import fr.seblaporte.kitchenvault.ai.planner.CandidateRequest;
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
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@Service
public class WeeklyMealPlanService {

    private static final Logger log = LoggerFactory.getLogger(WeeklyMealPlanService.class);

    /** Marks the start of the free-text user message inside the enriched prompt. */
    public static final String USER_MESSAGE_MARKER = "[Message utilisateur]\n";
    static final String CANDIDATES_MARKER = "[Recettes candidates]";

    private final WeeklyMealPlanAgent agent;
    private final WeeklyPlanSessionRepository sessionRepository;
    private final MealPlanService mealPlanService;
    private final RecipeRepository recipeRepository;
    private final RecipeListService recipeListService;
    private final RecipeCandidateSelector candidateSelector;
    private final AiProperties.PlannerProperties plannerProperties;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public WeeklyMealPlanService(WeeklyMealPlanAgent agent,
                                 WeeklyPlanSessionRepository sessionRepository,
                                 MealPlanService mealPlanService,
                                 RecipeRepository recipeRepository,
                                 RecipeListService recipeListService,
                                 RecipeCandidateSelector candidateSelector,
                                 AiProperties aiProperties) {
        this.agent = agent;
        this.sessionRepository = sessionRepository;
        this.mealPlanService = mealPlanService;
        this.recipeRepository = recipeRepository;
        this.recipeListService = recipeListService;
        this.candidateSelector = candidateSelector;
        this.plannerProperties = aiProperties.planner();
    }

    @Transactional
    public WeeklyPlanChatResponse processChat(WeeklyPlanChatRequest request) {
        if (recipeRepository.count() == 0) {
            throw new EmptyRecipeBaseException(
                    "Vous n'avez pas encore de recettes dans votre base. Ajoutez des recettes pour utiliser la planification IA.");
        }

        WeeklyPlanSession session = sessionRepository.findById(request.getSessionId())
                .orElseGet(() -> new WeeklyPlanSession(request.getSessionId(), request.getWeekStart()));
        session.setLastActiveAt(Instant.now());
        PlannerConstraints requestConstraints = PlannerConstraints.from(request.getConstraints());
        if (requestConstraints != null) {
            session.setConstraints(serialize(requestConstraints));
        }
        sessionRepository.save(session);
        PlannerConstraints constraints = deserializeConstraints(session.getConstraints());

        List<MealPlanEntry> currentPlan = mealPlanService.getWeekPlan(request.getWeekStart());
        List<RecipeCandidate> candidates = selectCandidates(request, session, constraints, currentPlan);
        String enrichedMessage = buildEnrichedMessage(request, session, constraints, currentPlan, candidates);

        WeeklyPlanAgentResult result;
        try {
            result = agent.chat(request.getSessionId(), enrichedMessage);
        } catch (Exception e) {
            log.error("Weekly meal plan agent error for session {}: {}", request.getSessionId(), e.getMessage(), e);
            throw e;
        }

        // Reload session after agent call (memory store may have updated it externally)
        session = sessionRepository.findById(request.getSessionId()).orElseThrow();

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

        return new WeeklyPlanChatResponse()
                .reply(reply)
                .proposedChanges(pendingDtos.isEmpty() ? null : pendingDtos)
                .quickActions(quickActionDtos.isEmpty() ? null : quickActionDtos);
    }

    private List<RecipeCandidate> selectCandidates(WeeklyPlanChatRequest request, WeeklyPlanSession session,
                                                   PlannerConstraints constraints, List<MealPlanEntry> currentPlan) {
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
                constraints != null ? constraints.semanticQuery() : null,
                count));
    }

    private void rememberProposedRecipes(WeeklyPlanSession session, List<MealSlotAssignment> assignments) {
        Set<String> proposed = new LinkedHashSet<>(deserializeIds(session.getProposedRecipeIds()));
        assignments.stream().map(MealSlotAssignment::recipeId).forEach(proposed::add);
        session.setProposedRecipeIds(serialize(proposed));
        sessionRepository.save(session);
    }

    private String buildEnrichedMessage(WeeklyPlanChatRequest request, WeeklyPlanSession session,
                                        PlannerConstraints constraints, List<MealPlanEntry> currentPlan,
                                        List<RecipeCandidate> candidates) {
        StringBuilder sb = new StringBuilder();
        sb.append("[Contexte de session]\n");
        sb.append("sessionId: ").append(request.getSessionId()).append("\n");
        sb.append("weekStart: ").append(request.getWeekStart()).append("\n");
        sb.append("initialDone: ").append(session.isInitialDone()).append("\n\n");

        sb.append("[Planning courant — semaine du ").append(request.getWeekStart()).append("]\n");
        for (int i = 0; i < 7; i++) {
            LocalDate date = request.getWeekStart().plusDays(i);
            String lunch = findSlot(currentPlan, date, MealType.LUNCH);
            String dinner = findSlot(currentPlan, date, MealType.DINNER);
            sb.append(date.getDayOfWeek()).append(" ").append(date)
                    .append(" | Déjeuner: ").append(lunch)
                    .append(" | Dîner: ").append(dinner).append("\n");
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
        sb.append(RecipeCandidateFormatter.format(candidates)).append("\n");

        sb.append(USER_MESSAGE_MARKER).append(request.getMessage());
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
