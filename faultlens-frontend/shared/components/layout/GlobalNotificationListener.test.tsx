import { act } from "@testing-library/react";
import type { ReactElement } from "react";
import toast from "react-hot-toast";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { IntlWrapper, render, screen } from "@/test/rtl";
import { signInAs } from "@/test/utils";
import { useAuthStore } from "@/features/auth/store/auth.store";
import { GlobalNotificationListener } from "./GlobalNotificationListener";

/** Minimal stand-in for the browser WebSocket; the test pushes server messages by hand. */
class FakeWebSocket {
  static instances: FakeWebSocket[] = [];
  onopen: (() => void) | null = null;
  onmessage: ((event: { data: string }) => void) | null = null;
  onerror: ((event: Event) => void) | null = null;
  onclose: ((event: { code: number }) => void) | null = null;
  constructor(
    public url: string,
    public protocols?: string | string[],
  ) {
    FakeWebSocket.instances.push(this);
  }
  close() {}
  send() {}
}

describe("GlobalNotificationListener outside a project (e.g. /settings)", () => {
  beforeEach(() => {
    FakeWebSocket.instances = [];
    vi.stubGlobal("WebSocket", FakeWebSocket);
    signInAs("ADMIN", "alice");
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
    useAuthStore.setState({ token: null, user: null });
  });

  it("opens the user's own channel without a project parameter", () => {
    render(<GlobalNotificationListener />);

    expect(FakeWebSocket.instances).toHaveLength(1);
    const socket = FakeWebSocket.instances[0];
    expect(socket.url).not.toContain("project=");
    expect(socket.protocols?.[0]).toBe("bearer");
  });

  it("shows an alarm or test notification that arrives on it", () => {
    const custom = vi.spyOn(toast, "custom").mockImplementation(() => "");
    render(<GlobalNotificationListener />);

    act(() =>
      FakeWebSocket.instances[0].onmessage?.({
        data: JSON.stringify({ type: "ALARM", title: "Test", message: "hello" }),
      }),
    );

    expect(custom).toHaveBeenCalledTimes(1);
  });

  it.each([
    ["en", { title_en: "Disk full", message_en: "Group ID: 1" }, ["Disk full", "Group ID: 1"]],
    ["en", {}, ["Disk doldu", "Grup ID: 1"]],
    ["tr", { title_en: "Disk full", message_en: "Group ID: 1" }, ["Disk doldu", "Grup ID: 1"]],
  ] as const)("writes the alarm toast in %s from %j", (locale, english, expected) => {
    const custom = vi.spyOn(toast, "custom").mockImplementation(() => "");
    render(
      <IntlWrapper locale={locale}>
        <GlobalNotificationListener />
      </IntlWrapper>,
    );

    act(() =>
      FakeWebSocket.instances[0].onmessage?.({
        data: JSON.stringify({
          type: "ALARM",
          title: "Disk doldu",
          message: "Grup ID: 1",
          ...english,
        }),
      }),
    );
    const content = custom.mock.calls[0][0] as (item: {
      visible: boolean;
      id: string;
    }) => ReactElement;
    render(content({ visible: true, id: "1" }));

    for (const text of expected) expect(screen.getByText(text)).toBeInTheDocument();
  });

  it("stays closed without a session", () => {
    useAuthStore.setState({ token: null, user: null });

    render(<GlobalNotificationListener />);

    expect(FakeWebSocket.instances).toHaveLength(0);
  });
});
