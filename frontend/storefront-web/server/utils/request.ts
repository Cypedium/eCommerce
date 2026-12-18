import { InvalidInput, type Problem } from "@shop/shared";
import { createError, readBody, type H3Event } from "h3";

/**
 * Reads the JSON body and parses it with one of the shared request rules (`parseAddCartItem`, `parseCheckoutRequest`…).
 * A broken rule answers 400 with a problem detail the page can show, like every other BFF error.
 */
export const readParsedBody = async <T>(event: H3Event, parse: (body: unknown) => T): Promise<T> => {
  const body: unknown = await readBody(event);
  try {
    return parse(body);
  } catch (error) {
    if (!(error instanceof InvalidInput)) throw error;
    const problem: Problem = { title: "Bad request", status: 400, detail: error.message };
    throw createError({ statusCode: 400, statusMessage: problem.title, data: problem });
  }
};
