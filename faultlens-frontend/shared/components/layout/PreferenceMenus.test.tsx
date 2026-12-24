import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it } from "vitest";
import { render, screen } from "@/test/rtl";
import { DEFAULT_THEME, THEMES } from "@/shared/lib/theme";
import { useUIStore } from "@/shared/store/ui.store";
import { ThemeMenu } from "./PreferenceMenus";

const EXPECTED_LABELS = [
  "Beyaz",
  "Siyah",
  "Sahil",
  "Yaban mersini",
  "Pamuk şeker",
  "Gece denizi",
  "Limonata",
  "Orman",
  "Fıstık",
  "Vişne",
];

describe("ThemeMenu", () => {
  beforeEach(() => {
    useUIStore.setState({ theme: DEFAULT_THEME });
  });

  it("lists all 10 named themes and no legacy Koyu/Açık/Sistem items", async () => {
    const user = userEvent.setup();
    render(<ThemeMenu />);

    await user.click(screen.getByRole("button", { name: "Tema" }));

    const items = screen.getAllByRole("menuitemradio");
    expect(items).toHaveLength(THEMES.length);
    for (const label of EXPECTED_LABELS) {
      expect(screen.getByRole("menuitemradio", { name: label })).toBeInTheDocument();
    }
    for (const legacy of ["Koyu", "Açık", "Sistem"]) {
      expect(screen.queryByRole("menuitemradio", { name: legacy })).not.toBeInTheDocument();
    }
  });

  it("updates the UI store when a theme is chosen", async () => {
    const user = userEvent.setup();
    render(<ThemeMenu />);

    await user.click(screen.getByRole("button", { name: "Tema" }));
    await user.click(screen.getByRole("menuitemradio", { name: "Orman" }));

    expect(useUIStore.getState().theme).toBe("orman");
  });
});
