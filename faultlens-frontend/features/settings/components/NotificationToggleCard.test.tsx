import { describe, expect, it, vi } from "vitest";
import { render, screen } from "@/test/rtl";
import { NotificationToggleCard } from "./NotificationToggleCard";

describe("NotificationToggleCard", () => {
  it("renders help beside the heading without changing the switch or section name", () => {
    render(
      <NotificationToggleCard
        id="email"
        title="E-posta"
        description="Alarmları e-posta ile gönderir."
        icon={<span />}
        enabled={false}
        onToggle={vi.fn()}
        help={<button type="button">Yardım: E-posta</button>}
      >
        <p>Ayarlar</p>
      </NotificationToggleCard>,
    );

    const heading = screen.getByRole("heading", { level: 3, name: "E-posta" });
    const help = screen.getByRole("button", { name: "Yardım: E-posta" });
    const toggle = screen.getByRole("switch", { name: "E-posta" });
    const section = screen.getByRole("region", { name: "E-posta" });

    expect(heading).toHaveTextContent(/^E-posta$/);
    expect(heading).not.toContainElement(help);
    expect(heading.parentElement).toContainElement(help);
    expect(toggle).toHaveAccessibleName("E-posta");
    expect(section).toContainElement(help);
    expect(screen.queryByText("Ayarlar")).not.toBeInTheDocument();
  });

  it("expands settings when enabled", () => {
    render(
      <NotificationToggleCard
        id="slack"
        title="Slack"
        description="Belirlenen kanala iletir."
        icon={<span />}
        enabled
        onToggle={vi.fn()}
        help={<button type="button">Yardım: Slack</button>}
      >
        <p>Slack ayarları</p>
      </NotificationToggleCard>,
    );

    expect(screen.getByText("Slack ayarları")).toBeInTheDocument();
  });
});
