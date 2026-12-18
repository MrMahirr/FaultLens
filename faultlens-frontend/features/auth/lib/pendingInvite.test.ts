import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { clearLocalSession } from "./localSession";
import { useAuthStore } from "../store/auth.store";
import {
  afterSignInPath,
  clearPendingInvite,
  INVITE_LIFETIME_MS,
  INVITE_PATH,
  readPendingInvite,
  savePendingInvite,
} from "./pendingInvite";

describe("pendingInvite", () => {
  beforeEach(() => {
    sessionStorage.clear();
  });

  it("keeps the token in sessionStorage only", () => {
    savePendingInvite("secret-token");
    expect(readPendingInvite()).toBe("secret-token");
    expect(sessionStorage.length).toBe(1);
    expect(localStorage.length).toBe(0);
  });

  it("forgets it when cleared", () => {
    savePendingInvite("secret-token");
    clearPendingInvite();
    expect(readPendingInvite()).toBeNull();
  });

  it("sends a sign-in back to the fixed invitation path while one waits", () => {
    expect(afterSignInPath("/dashboard")).toBe("/dashboard");
    savePendingInvite("secret-token");
    expect(afterSignInPath("/dashboard")).toBe(INVITE_PATH);
    expect(afterSignInPath("/onboarding")).toBe("/invite");
  });

  it("never puts the token in the path it returns", () => {
    savePendingInvite("secret-token");
    expect(afterSignInPath("/dashboard")).not.toContain("secret-token");
  });

  it("treats a blank or unreadable value as no token", () => {
    sessionStorage.setItem("faultlens:pending-invite", "   ");
    expect(readPendingInvite()).toBeNull();
    sessionStorage.setItem("faultlens:pending-invite", "not json");
    expect(readPendingInvite()).toBeNull();
    sessionStorage.setItem("faultlens:pending-invite", JSON.stringify({ token: "x" }));
    expect(readPendingInvite()).toBeNull();
  });

  describe("lifetime", () => {
    beforeEach(() => vi.useFakeTimers());
    afterEach(() => vi.useRealTimers());

    it("holds the token for 30 minutes and no longer", () => {
      expect(INVITE_LIFETIME_MS).toBe(30 * 60 * 1000);
      savePendingInvite("secret-token");

      vi.advanceTimersByTime(INVITE_LIFETIME_MS - 1000);
      expect(readPendingInvite()).toBe("secret-token");

      vi.advanceTimersByTime(2000);
      expect(readPendingInvite()).toBeNull();
      expect(afterSignInPath("/dashboard")).toBe("/dashboard");
    });

    it("removes an expired token from storage when it is read", () => {
      savePendingInvite("secret-token");
      vi.advanceTimersByTime(INVITE_LIFETIME_MS + 1);
      readPendingInvite();
      expect(sessionStorage.length).toBe(0);
    });

    it("starts the clock again when the same tab saves a new link", () => {
      savePendingInvite("first");
      vi.advanceTimersByTime(INVITE_LIFETIME_MS - 1000);
      savePendingInvite("second");
      vi.advanceTimersByTime(INVITE_LIFETIME_MS - 1000);
      expect(readPendingInvite()).toBe("second");
    });
  });

  describe("signing out", () => {
    it.each([
      [
        "the store's logout (voluntary, forced and expired sessions all end there)",
        () => useAuthStore.getState().logout(),
      ],
      ["clearLocalSession (all sessions, account deletion)", () => clearLocalSession()],
    ])("forgets the token on %s", (_name, signOut) => {
      savePendingInvite("secret-token");
      signOut();
      expect(readPendingInvite()).toBeNull();
      expect(afterSignInPath("/dashboard")).toBe("/dashboard");
    });
  });
});
