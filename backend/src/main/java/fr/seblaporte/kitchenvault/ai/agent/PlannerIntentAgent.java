package fr.seblaporte.kitchenvault.ai.agent;

import dev.langchain4j.agentic.Agent;
import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.UserMessage;

/**
 * Traduit une demande en langage naturel en contraintes structurées, appliquées ensuite en
 * code par {@code RecipeCandidateSelector}. Appel court, sans mémoire ni contexte de recettes.
 */
public interface PlannerIntentAgent {

    @SystemMessage("""
            Tu analyses une demande de planification de repas rédigée en français.
            Tu n'inventes rien : tu extrais seulement ce que l'utilisateur exprime explicitement.

            - desire : ce que l'utilisateur a envie de manger (ingrédients, cuisine, style), reformulé en
              quelques mots-clés. null si la demande ne contient aucune envie culinaire (ex. "Génère mon menu",
              "Oui, modifier", "Change le dîner de lundi", "Proposer autre chose").
            - excludedIngredients : ingrédients refusés ("sans porc", "pas de champignons", "je n'aime pas
              la coriandre"). Un régime se traduit en ingrédients concrets : "végétarien" → viande, poisson,
              poulet, boeuf, porc, veau, agneau, jambon, lardon, chorizo, saumon, thon, crevette ;
              "sans lactose" → lait, crème, beurre, fromage. Liste vide sinon.
            - maxTotalMinutes : seulement si TOUS les repas doivent respecter une durée ("rien de plus de
              30 minutes", "que des plats rapides" → 30). null si cela ne vise que certains jours.
            """)
    @Agent(description = "Extrait l'envie, les exclusions et la durée maximale d'une demande de planification")
    PlannerIntent extract(@UserMessage String request);
}
