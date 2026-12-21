package fr.seblaporte.kitchenvault.controller;

import fr.seblaporte.kitchenvault.ai.agent.RecipeSuggestionAgent;
import fr.seblaporte.kitchenvault.ai.agent.RecipeSuggestionResult;
import fr.seblaporte.kitchenvault.ai.memory.PostgresChatMemoryStore;
import fr.seblaporte.kitchenvault.generated.api.ChatApiController;
import fr.seblaporte.kitchenvault.mapper.RecipeMapper;
import fr.seblaporte.kitchenvault.service.RecipeService;
import fr.seblaporte.kitchenvault.service.WeeklyMealPlanService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;


import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = {ChatApiController.class})
@Import(ChatDelegate.class)
class ChatDelegateTest {

    @Autowired MockMvc mockMvc;

    @MockitoBean RecipeSuggestionAgent recipeSuggestionAgent;
    @MockitoBean PostgresChatMemoryStore chatMemoryStore;
    @MockitoBean RecipeService recipeService;
    @MockitoBean RecipeMapper recipeMapper;
    @MockitoBean WeeklyMealPlanService weeklyMealPlanService;

    @Test
    void chatRecipe_validRequest_returns200WithReply() throws Exception {
        when(recipeSuggestionAgent.suggestRecipes("session-1", "Quelles recettes de saison ?"))
                .thenReturn(new RecipeSuggestionResult("Voici quelques recettes de saison…", List.of()));

        mockMvc.perform(post("/api/v1/chat/recipe")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"sessionId":"session-1","message":"Quelles recettes de saison ?"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reply").value("Voici quelques recettes de saison…"));
    }

    @Test
    void chatRecipe_workflowThrows_returns503() throws Exception {
        when(recipeSuggestionAgent.suggestRecipes("session-1", "test"))
                .thenThrow(new RuntimeException("API unavailable"));

        mockMvc.perform(post("/api/v1/chat/recipe")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"sessionId":"session-1","message":"test"}
                                """))
                .andExpect(status().isServiceUnavailable());
    }

    @Test
    void chatRecipe_newSession_doesNotTouchOtherSessionsMemory() throws Exception {
        when(recipeSuggestionAgent.suggestRecipes(anyString(), anyString())).thenReturn(new RecipeSuggestionResult("ok", List.of()));

        mockMvc.perform(post("/api/v1/chat/recipe")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"sessionId":"session-1","message":"premier message"}
                                """))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/chat/recipe")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"sessionId":"session-2","message":"nouvelle session"}
                                """))
                .andExpect(status().isOk());

        // La mémoire est isolée par sessionId : aucune purge, ni globale ni ciblée.
        verifyNoInteractions(chatMemoryStore);
    }

}
