import type { Problem } from "@shop/shared";

/** A non-2xx answer from APIM / a backend service, carrying its RFC 7807 body. */
export class BackendError extends Error {
  readonly status: number;
  readonly problem: Problem;

  constructor(status: number, problem: Problem) {
    super(problem.detail ?? problem.title);
    this.status = status;
    this.problem = problem;
  }
}

export const toProblem = async (response: Response): Promise<Problem> => {
  try {
    const body = (await response.json()) as Partial<Problem>;
    return { title: body.title ?? response.statusText, status: response.status, detail: body.detail };
  } catch {
    return { title: response.statusText || "Request failed", status: response.status };
  }
};
