import { createHash, randomBytes } from "node:crypto";

export const randomToken = (bytes = 32): string => randomBytes(bytes).toString("base64url");

/** RFC 7636 S256 code challenge for a verifier. */
export const codeChallengeFor = (verifier: string): string =>
  createHash("sha256").update(verifier).digest("base64url");

export const createPkcePair = (): { verifier: string; challenge: string } => {
  const verifier = randomToken(32);
  return { verifier, challenge: codeChallengeFor(verifier) };
};
