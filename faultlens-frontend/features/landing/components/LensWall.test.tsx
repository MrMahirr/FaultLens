import { fireEvent, render, screen } from "@/test/rtl";
import { afterAll, afterEach, describe, expect, it } from "vitest";
import { LensWall } from "./LensWall";

const REDUCED_QUERY = "(prefers-reduced-motion: reduce)";

function mockMatchMedia(reduced: boolean) {
  window.matchMedia = ((query: string) => ({
    matches: query === REDUCED_QUERY ? reduced : false,
    media: query,
    addEventListener: () => {},
    removeEventListener: () => {},
  })) as unknown as typeof window.matchMedia;
}

describe("LensWall", () => {
  const originalMatchMedia = window.matchMedia;
  const originalMotion = document.documentElement.dataset.motion;

  afterEach(() => {
    if (originalMotion === undefined) {
      delete document.documentElement.dataset.motion;
    } else {
      document.documentElement.dataset.motion = originalMotion;
    }
  });

  afterAll(() => {
    window.matchMedia = originalMatchMedia;
  });

  it("toggles the pause button name and pressed state when motion is allowed", () => {
    document.documentElement.dataset.motion = "on";
    mockMatchMedia(false);

    render(<LensWall />);

    const pauseBtn = screen.getByRole("button", { name: "Merceği durdur" });
    expect(pauseBtn).toHaveAttribute("aria-pressed", "false");

    fireEvent.click(pauseBtn);
    const playBtn = screen.getByRole("button", { name: "Merceği hareket ettir" });
    expect(playBtn).toHaveAttribute("aria-pressed", "true");

    fireEvent.click(playBtn);
    expect(screen.getByRole("button", { name: "Merceği durdur" })).toHaveAttribute(
      "aria-pressed",
      "false",
    );
  });

  it("omits the pause button when reduced motion is requested", () => {
    document.documentElement.dataset.motion = "on";
    mockMatchMedia(true);

    render(<LensWall />);

    expect(screen.queryByRole("button", { name: "Merceği durdur" })).not.toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Merceği hareket ettir" })).not.toBeInTheDocument();
  });

  it("renders the error phrase starting directly with the connection timeout message", () => {
    document.documentElement.dataset.motion = "off";
    mockMatchMedia(false);

    render(<LensWall />);

    // Base and focus layers each render the 4 repeated error rows.
    const matches = screen.getAllByText("Connection is not available, timed out after 3000ms");
    expect(matches).toHaveLength(8);
  });
});
