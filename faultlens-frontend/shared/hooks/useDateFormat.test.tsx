import { afterEach, describe, expect, it, vi } from "vitest";
import { NextIntlClientProvider } from "next-intl";
import { renderHook } from "@testing-library/react";
import type { ReactNode } from "react";
import { useDateFormat } from "./useDateFormat";

const wrapper = ({ children }: { children: ReactNode }) => (
  <NextIntlClientProvider locale="tr" messages={{}} timeZone="UTC">
    {children}
  </NextIntlClientProvider>
);

describe("useDateFormat.relative", () => {
  afterEach(() => vi.useRealTimers());

  it("reads an event created after the last render tick as past, not future", () => {
    vi.useFakeTimers();
    vi.setSystemTime(new Date("2026-01-01T10:00:00Z"));
    const { result } = renderHook(() => useDateFormat(), { wrapper });
    // 23 seconds pass without a re-render; the event happened 5 seconds before "now".
    vi.setSystemTime(new Date("2026-01-01T10:00:23Z"));

    expect(result.current.relative("2026-01-01T10:00:18Z")).toBe("5 saniye önce");
  });

  it("clamps a timestamp ahead of the browser clock to now", () => {
    vi.useFakeTimers();
    vi.setSystemTime(new Date("2026-01-01T10:00:00Z"));
    const { result } = renderHook(() => useDateFormat(), { wrapper });

    expect(result.current.relative("2026-01-01T10:00:30Z")).not.toMatch(/sonra/);
  });
});
