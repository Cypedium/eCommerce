import type { Problem } from "@shop/shared";

/** A failed API call, with the service's RFC 7807 problem details. */
export class ApiError extends Error {
  readonly status: number;
  readonly problem: Problem;

  constructor(problem: Problem) {
    super(problem.detail ?? problem.title);
    this.status = problem.status;
    this.problem = problem;
  }
}

type FetchLike = typeof fetch;

export const createHttp = (getToken: () => string | null, fetchImpl: FetchLike = (...args) => fetch(...args)) => {
  const request = async <T>(url: string, init: RequestInit = {}): Promise<T> => {
    const token = getToken();
    if (!token) throw new ApiError({ title: "Unauthorized", status: 401, detail: "Your session has ended. Sign in again." });
    const headers = new Headers(init.headers);
    headers.set("authorization", `Bearer ${token}`);
    headers.set("accept", "application/json");
    if (init.body !== undefined) headers.set("content-type", "application/json");
    let response: Response;
    try {
      response = await fetchImpl(url, { ...init, headers });
    } catch {
      throw new ApiError({ title: "Network error", status: 0, detail: "Could not reach the server. Check your connection." });
    }
    if (!response.ok) {
      let problem: Problem = { title: response.statusText || "Request failed", status: response.status };
      try {
        const body = (await response.json()) as Partial<Problem>;
        problem = { title: body.title ?? problem.title, status: response.status, detail: body.detail };
      } catch {
        // Non-JSON error body: keep the status text.
      }
      throw new ApiError(problem);
    }
    return (await response.json()) as T;
  };
  return { request };
};

export type Http = ReturnType<typeof createHttp>;

export const errorMessage = (error: unknown): string => {
  if (error instanceof ApiError) {
    if (error.status === 403) return "You do not have access to this.";
    return error.problem.detail ?? error.problem.title;
  }
  return "Something went wrong. Please try again.";
};
