import { HttpErrorResponse } from '@angular/common/http';
import { aiErrorMessage } from './ai-error';

describe('aiErrorMessage', () => {
  it('returns a dedicated message when the OVH token is rejected', () => {
    const err = new HttpErrorResponse({ status: 503, error: { message: 'x', code: 'AI_AUTHENTICATION_FAILED' } });
    expect(aiErrorMessage(err, 'défaut')).toContain('jeton OVH');
  });

  it('falls back to the default message without a known code', () => {
    expect(aiErrorMessage(new HttpErrorResponse({ status: 500 }), 'défaut')).toBe('défaut');
    expect(aiErrorMessage(new Error('boom'), 'défaut')).toBe('défaut');
  });
});
