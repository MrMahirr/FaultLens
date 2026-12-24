import type { BrowserContext, Route } from "@playwright/test";

export type Answer = (route: Route) => Promise<void>;

/**
 * Answers the test gives instead of the backend, for things a recording cannot do for real. Every
 * answer must be used: one left over means the app no longer calls the API the way it is mocked.
 */
export class HelpMocks {
  private readonly answers: Array<{ label: string; used: boolean }> = [];

  constructor(private readonly context: BrowserContext) {}

  /** The n-th matching request gets the n-th answer; later ones get the last. */
  async on(method: string, path: RegExp, ...answers: Answer[]): Promise<void> {
    const states = answers.map((_, index) => ({
      label: `${method} ${path.source} #${index + 1}`,
      used: false,
    }));
    this.answers.push(...states);
    let calls = 0;
    await this.context.route(
      (url) => path.test(url.pathname),
      async (route) => {
        if (route.request().method() !== method) return route.fallback();
        const index = Math.min(calls++, answers.length - 1);
        states[index].used = true;
        await answers[index](route);
      },
    );
  }

  /**
   * Keeps a live socket open with nothing coming through it, so that background notifications do
   * not cover the screen. Counts as a mocked answer: a socket the app never opens fails the run.
   */
  async silence(path: RegExp): Promise<void> {
    const state = { label: `WebSocket ${path.source}`, used: false };
    this.answers.push(state);
    await this.context.routeWebSocket(
      (url) => path.test(url.pathname),
      () => {
        state.used = true;
      },
    );
  }

  unused(): string[] {
    return this.answers.filter((answer) => !answer.used).map((answer) => answer.label);
  }
}

/** A successful API envelope, with the CORS headers the browser expects from the backend. */
export function answerWith(route: Route, data: unknown, status = 200): Promise<void> {
  return route.fulfill({
    status,
    contentType: "application/json",
    headers: {
      "access-control-allow-origin": route.request().headers()["origin"],
      "access-control-allow-credentials": "true",
    },
    body: JSON.stringify({
      success: true,
      data,
      message: "OK",
      timestamp: new Date().toISOString(),
    }),
  });
}

/** Lets the backend answer and changes its data before the app sees it. */
export async function answerChanged<T>(route: Route, change: (data: T) => void): Promise<void> {
  const response = await route.fetch();
  const body = (await response.json()) as { data: T };
  change(body.data);
  await route.fulfill({ response, json: body });
}
