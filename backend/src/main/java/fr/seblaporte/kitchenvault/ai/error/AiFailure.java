package fr.seblaporte.kitchenvault.ai.error;

import dev.langchain4j.exception.AuthenticationException;
import dev.langchain4j.exception.HttpException;
import dev.langchain4j.exception.InternalServerException;
import dev.langchain4j.exception.RateLimitException;
import dev.langchain4j.exception.TimeoutException;
import fr.seblaporte.kitchenvault.generated.model.AiErrorCode;

/**
 * Cause d'un échec d'appel au service IA, pour un message dédié au front et à l'admin plutôt
 * qu'un simple 503 (ex. distinguer un jeton OVH expiré d'une panne passagère).
 */
public final class AiFailure {

    private AiFailure() {}

    public static AiErrorCode classify(Throwable error) {
        for (Throwable t = error; t != null; t = t.getCause()) {
            if (t instanceof AuthenticationException) {
                return AiErrorCode.AI_AUTHENTICATION_FAILED;
            }
            if (t instanceof TimeoutException || t instanceof RateLimitException
                    || t instanceof InternalServerException || t instanceof java.net.http.HttpTimeoutException
                    || t instanceof java.net.ConnectException) {
                return AiErrorCode.AI_UNAVAILABLE;
            }
            if (t instanceof HttpException http && (http.statusCode() == 401 || http.statusCode() == 403)) {
                return AiErrorCode.AI_AUTHENTICATION_FAILED;
            }
            if (t instanceof HttpException http && http.statusCode() >= 500) {
                return AiErrorCode.AI_UNAVAILABLE;
            }
        }
        return AiErrorCode.AI_ERROR;
    }

    /** Message affichable, en français, pour une cause donnée. */
    public static String message(AiErrorCode code) {
        return switch (code) {
            case AI_AUTHENTICATION_FAILED ->
                    "Le service IA refuse l'authentification : le jeton OVH AI Endpoints est expiré ou invalide.";
            case AI_UNAVAILABLE -> "Le service IA est momentanément indisponible. Réessayez dans quelques instants.";
            case AI_ERROR -> "L'assistant IA n'a pas pu traiter la demande.";
        };
    }

    /** Wraps any failure of an AI call so that the API answers 503 with its cause. */
    public static AiServiceException wrap(Throwable error) {
        return error instanceof AiServiceException ai ? ai : new AiServiceException(classify(error), error);
    }

    public static class AiServiceException extends RuntimeException {
        private final AiErrorCode code;

        public AiServiceException(AiErrorCode code, Throwable cause) {
            super(message(code), cause);
            this.code = code;
        }

        public AiErrorCode code() {
            return code;
        }
    }
}
