/**
 * A failed classification. `fatal` means every later call will fail the same way
 * (bad API key, unknown model), so the batch stops instead of burning retries.
 * `usage` is set when the model ran and tokens were billed anyway.
 */
export class ProviderError extends Error {
  constructor(message, { fatal = false, status, usage } = {}) {
    super(message);
    this.name = 'ProviderError';
    this.fatal = fatal;
    this.status = status;
    this.usage = usage;
  }
}
