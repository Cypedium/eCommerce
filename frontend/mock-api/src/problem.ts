import type { Problem } from "@shop/shared";

/** An error that becomes an RFC 7807 response. */
export class ProblemError extends Error {
  readonly status: number;
  readonly title: string;
  readonly detail?: string;

  constructor(status: number, title: string, detail?: string) {
    super(detail ?? title);
    this.status = status;
    this.title = title;
    this.detail = detail;
  }

  toProblem(): Problem {
    return { type: "about:blank", title: this.title, status: this.status, detail: this.detail };
  }
}

export const notFound = (what: string): ProblemError => new ProblemError(404, "Not Found", `${what} not found`);
export const badRequest = (detail: string): ProblemError => new ProblemError(400, "Bad Request", detail);
export const conflict = (detail: string): ProblemError => new ProblemError(409, "Conflict", detail);
