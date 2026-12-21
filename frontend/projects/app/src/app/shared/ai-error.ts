import { HttpErrorResponse } from '@angular/common/http';

/** Codes renvoyés par le back dans ErrorDto.code quand un appel au service IA échoue (503). */
export type AiErrorCode = 'AI_AUTHENTICATION_FAILED' | 'AI_UNAVAILABLE' | 'AI_ERROR';

const MESSAGES: Record<AiErrorCode, string> = {
  AI_AUTHENTICATION_FAILED:
    'Le service IA refuse l\'authentification : le jeton OVH AI Endpoints est expiré ou invalide. Renouvelez-le dans la configuration du serveur.',
  AI_UNAVAILABLE: 'Le service IA est momentanément indisponible. Réessayez dans quelques instants.',
  AI_ERROR: 'L\'assistant IA n\'a pas pu traiter la demande. Veuillez réessayer.',
};

/** Message lisible pour une panne de l'IA, selon la cause renvoyée par le back ; sinon le message par défaut. */
export function aiErrorMessage(err: unknown, fallback: string): string {
  const code = err instanceof HttpErrorResponse ? (err.error?.code as AiErrorCode | undefined) : undefined;
  return (code && MESSAGES[code]) ?? fallback;
}

export function aiErrorLabel(code: AiErrorCode | null | undefined): string | null {
  return code ? MESSAGES[code] ?? null : null;
}
