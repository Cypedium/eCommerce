const CONFLICT = 409;

/**
 * The Idempotency-Key of the current checkout attempt. A double click or a retry after a timeout repeats the key, so it
 * cannot create two orders. After a 409 the server has said no to this attempt for good (it would repeat that answer),
 * so the next try is a new attempt with a new key.
 */
export const createCheckoutAttempt = (newKey: () => string = () => crypto.randomUUID()) => {
  let key = newKey();
  return {
    key: (): string => key,
    failed: (status: number | undefined): void => {
      if (status === CONFLICT) key = newKey();
    },
  };
};
