package fr.seblaporte.kitchenvault.ai.agent;

import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.UserMessage;

/**
 * Range les articles d'une liste de courses par rayon. C'est la seule tâche laissée au LLM dans
 * la consolidation : exclusions, fusions et sommes sont faites en code, et les catégories déjà
 * connues viennent d'un cache ({@code ingredient_category}).
 */
public interface IngredientCategorizationAgent {

    @SystemMessage("""
            Tu ranges des articles de liste de courses par rayon de supermarché, en France.
            Chaque ligne de la demande est un article précédé de son numéro. Pour chaque article, renvoie
            son numéro (ref) et sa catégorie, sans en oublier ni en inventer :
            - PRODUCE : fruits, légumes, herbes fraîches, champignons
            - MEAT : viandes, volailles, poissons, fruits de mer, charcuterie
            - DAIRY : produits laitiers, fromages, œufs, crème
            - BAKERY : pain, viennoiseries, pâtes à tarte, chapelure
            - GROCERY : pâtes, riz, céréales, légumineuses, conserves, bouillons, farines spéciales,
              huiles spéciales, sauces prêtes, chocolat, fruits secs
            - FROZEN : surgelés
            - SPICES : épices sèches, aromates secs, condiments, moutarde, ketchup, sauce soja
            - OTHER : tout ce qui ne rentre dans aucune catégorie ci-dessus
            """)
    IngredientCategorizationResult categorize(@UserMessage String numberedIngredients);
}
