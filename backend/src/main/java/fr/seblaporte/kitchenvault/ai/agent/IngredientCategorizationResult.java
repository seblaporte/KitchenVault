package fr.seblaporte.kitchenvault.ai.agent;

import dev.langchain4j.model.output.structured.Description;
import fr.seblaporte.kitchenvault.entity.ShoppingCategory;

import java.util.List;

@Description("rayon de chaque article de la liste de courses")
public record IngredientCategorizationResult(
        @Description("une entrée par article de la demande")
        List<CategorizedIngredient> items
) {
    @Description("rayon d'un article")
    public record CategorizedIngredient(
            @Description("numéro de l'article dans la demande")
            int ref,

            @Description("rayon : PRODUCE, MEAT, DAIRY, BAKERY, GROCERY, FROZEN, SPICES ou OTHER")
            ShoppingCategory category
    ) {}
}
