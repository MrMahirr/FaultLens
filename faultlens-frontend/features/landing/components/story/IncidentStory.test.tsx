import { afterEach, describe, expect, it, vi } from "vitest";
import { act, render, screen, within } from "@/test/rtl";
import { IncidentStory } from "./IncidentStory";

const EXPECTED_HEADINGS = [
  "Satırlar akmaya başlar",
  "Aynı hatalar birleşir",
  "Ne zaman başladığı belli olur",
  "Olası neden ve çözüm yazılır",
  "Ekibin haberi olur",
];

afterEach(() => {
  vi.unstubAllGlobals();
});

describe("IncidentStory", () => {
  it("renders the five steps in order with their headings", () => {
    render(<IncidentStory />);

    const section = document.getElementById("story");
    expect(section).toBeInTheDocument();
    expect(
      screen.getByRole("heading", { level: 2, name: "Bir hatanın izini birlikte sürelim" }),
    ).toBeInTheDocument();

    const list = screen.getByRole("list");
    const items = within(list).getAllByRole("listitem");
    expect(items).toHaveLength(5);

    const headings = items.map(
      (item) => within(item).getByRole("heading", { level: 3 }).textContent,
    );
    expect(headings).toEqual(EXPECTED_HEADINGS);
  });

  it("does not crash when IntersectionObserver is missing and shows the first step", () => {
    vi.stubGlobal("IntersectionObserver", undefined);

    const { container } = render(<IncidentStory />);

    const listItems = within(screen.getByRole("list")).getAllByRole("listitem");
    expect(listItems[0]).toHaveAttribute("data-active", "true");
    expect(listItems[1]).toHaveAttribute("data-active", "false");

    const firstScene = container.querySelector('[data-scene="lines"]');
    const secondScene = container.querySelector('[data-scene="group"]');
    expect(firstScene).toHaveAttribute("data-active", "true");
    expect(secondScene).toHaveAttribute("data-active", "false");
  });

  it("switches the active step when IntersectionObserver marks another step intersecting", () => {
    let observerCallback: IntersectionObserverCallback | null = null;
    const observed: Element[] = [];

    class MockIntersectionObserver implements IntersectionObserver {
      readonly root = null;
      readonly rootMargin = "";
      readonly scrollMargin = "";
      readonly thresholds = [0];

      constructor(cb: IntersectionObserverCallback) {
        observerCallback = cb;
      }

      observe(target: Element) {
        observed.push(target);
      }

      unobserve() {}
      disconnect() {}
      takeRecords() {
        return [];
      }
    }

    vi.stubGlobal("IntersectionObserver", MockIntersectionObserver);

    const { container } = render(<IncidentStory />);
    expect(observed).toHaveLength(5);

    act(() => {
      observerCallback?.(
        [
          {
            target: observed[2],
            isIntersecting: true,
          } as IntersectionObserverEntry,
        ],
        {} as IntersectionObserver,
      );
    });

    const listItems = within(screen.getByRole("list")).getAllByRole("listitem");
    expect(listItems[2]).toHaveAttribute("data-active", "true");
    expect(listItems[0]).toHaveAttribute("data-active", "false");

    const deployScene = container.querySelector('[data-scene="deploy"]');
    expect(deployScene).toHaveAttribute("data-active", "true");
  });

  it("avoids duplicate ids across mounted scenes", () => {
    const { container } = render(<IncidentStory />);
    const elementsWithId = Array.from(container.querySelectorAll("[id]"));
    const ids = elementsWithId.map((el) => el.id);
    expect(new Set(ids).size).toBe(ids.length);
  });
});
