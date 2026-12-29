import { MAILPIT_URL } from "./stack.ts";

/** How many emails with exactly this subject have arrived in Mailpit. */
export const emailsWithSubject = async (subject: string): Promise<number> => {
  const query = new URLSearchParams({ query: `subject:"${subject}"` });
  const response = await fetch(`${MAILPIT_URL}/api/v1/search?${query}`);
  if (!response.ok) throw new Error(`Mailpit answers ${response.status}`);
  const { messages } = (await response.json()) as { messages: { Subject: string }[] };
  return messages.filter((message) => message.Subject === subject).length;
};
