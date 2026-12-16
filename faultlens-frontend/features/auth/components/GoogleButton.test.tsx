import { fireEvent, render, screen } from "@/test/rtl";
import { describe, expect, it } from "vitest";
import { Endpoints } from "@/shared/api/endpoints";
import { GoogleButton } from "./GoogleButton";

describe("GoogleButton", () => {
  it("renders a native anchor pointing to the Google OAuth2 authorize endpoint with an inline SVG mark", () => {
    render(<GoogleButton />);

    const link = screen.getByRole("link", { name: "Google ile devam et" });
    expect(link).toHaveAttribute("href", Endpoints.AUTH.OAUTH_GOOGLE);
    expect(link).toHaveClass("btn-google");
    expect(link.querySelector("svg")).not.toBeNull();
    expect(link).not.toHaveAttribute("aria-busy");
    expect(screen.getByRole("status")).toHaveTextContent("");
  });

  it("enters a pending state on click, announces it via aria-live, blocks double clicks, and resets on bfcache pageshow", () => {
    render(<GoogleButton />);

    const link = screen.getByRole("link", { name: "Google ile devam et" });

    // Prevent jsdom navigation warning while still letting React's click handler run inside act().
    const firstClick = new MouseEvent("click", { bubbles: true, cancelable: true });
    link.addEventListener("click", (e) => e.preventDefault(), { once: true });
    fireEvent(link, firstClick);

    expect(link).toHaveAttribute("aria-busy", "true");
    expect(link).toHaveAttribute("aria-disabled", "true");
    expect(link).toHaveTextContent("Google’a yönlendiriliyor…");
    expect(screen.getByRole("status")).toHaveTextContent("Google’a yönlendiriliyor…");

    // Second click is prevented by the component itself.
    const secondClick = new MouseEvent("click", { bubbles: true, cancelable: true });
    fireEvent(link, secondClick);
    expect(secondClick.defaultPrevented).toBe(true);

    // Back-forward cache restore resets the button and live announcement.
    const pageShow = new Event("pageshow") as PageTransitionEvent;
    Object.defineProperty(pageShow, "persisted", { value: true });
    fireEvent(window, pageShow);

    expect(link).not.toHaveAttribute("aria-busy");
    expect(link).toHaveTextContent("Google ile devam et");
    expect(screen.getByRole("status")).toHaveTextContent("");
  });

  it("blocks navigation and does not enter pending state when disabled", () => {
    render(<GoogleButton disabled />);

    const link = screen.getByRole("link", { name: "Google ile devam et" });
    expect(link).toHaveAttribute("aria-disabled", "true");
    expect(link).toHaveAttribute("tabindex", "-1");

    const click = new MouseEvent("click", { bubbles: true, cancelable: true });
    fireEvent(link, click);

    expect(click.defaultPrevented).toBe(true);
    expect(link).not.toHaveAttribute("aria-busy");
    expect(link).toHaveTextContent("Google ile devam et");
    expect(screen.getByRole("status")).toHaveTextContent("");
  });

  it.each([
    ["ctrl", { ctrlKey: true }],
    ["meta", { metaKey: true }],
  ] as const)("lets %s-modified clicks pass through without locking the current tab", (_, init) => {
    render(<GoogleButton />);

    const link = screen.getByRole("link", { name: "Google ile devam et" });
    let preventedByComponent = false;
    link.addEventListener(
      "click",
      (e) => {
        preventedByComponent = e.defaultPrevented;
        // Stop jsdom navigation error after inspecting what React's handler did.
        e.preventDefault();
      },
      { once: true },
    );

    const click = new MouseEvent("click", { bubbles: true, cancelable: true, ...init });
    fireEvent(link, click);

    expect(preventedByComponent).toBe(false);
    expect(link).not.toHaveAttribute("aria-busy");
    expect(link).not.toHaveAttribute("aria-disabled");
    expect(link).toHaveTextContent("Google ile devam et");
  });
});
