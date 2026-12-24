import userEvent from "@testing-library/user-event";
import { describe, expect, it } from "vitest";
import { render, screen } from "@/test/rtl";
import { SourcesSection } from "./SourcesSection";

describe("SourcesSection", () => {
  it("switches source tabs on click and updates the active panel", async () => {
    const user = userEvent.setup();
    render(<SourcesSection />);

    const dockerTab = screen.getByRole("tab", { name: "Docker" });
    const sshTab = screen.getByRole("tab", { name: "SSH" });

    expect(dockerTab).toHaveAttribute("aria-selected", "true");
    expect(dockerTab).toHaveAttribute("tabindex", "0");
    expect(sshTab).toHaveAttribute("aria-selected", "false");
    expect(sshTab).toHaveAttribute("tabindex", "-1");
    expect(screen.getByRole("tabpanel")).toHaveTextContent("orders-api");

    await user.click(sshTab);

    expect(sshTab).toHaveAttribute("aria-selected", "true");
    expect(sshTab).toHaveAttribute("tabindex", "0");
    expect(dockerTab).toHaveAttribute("aria-selected", "false");
    expect(dockerTab).toHaveAttribute("tabindex", "-1");
    expect(screen.getByRole("tabpanel")).toHaveTextContent("deploy@10.0.4.12:/var/log/orders.log");
  });

  it("moves focus and activates tabs with Arrow, Home, and End keys", async () => {
    const user = userEvent.setup();
    render(<SourcesSection />);

    const dockerTab = screen.getByRole("tab", { name: "Docker" });
    const k8sTab = screen.getByRole("tab", { name: "Kubernetes" });
    const httpTab = screen.getByRole("tab", { name: "HTTP ve OpenTelemetry" });

    dockerTab.focus();
    expect(dockerTab).toHaveFocus();

    await user.keyboard("{ArrowDown}");
    expect(k8sTab).toHaveFocus();
    expect(k8sTab).toHaveAttribute("aria-selected", "true");
    expect(screen.getByRole("tabpanel")).toHaveTextContent("prod");

    await user.keyboard("{End}");
    expect(httpTab).toHaveFocus();
    expect(httpTab).toHaveAttribute("aria-selected", "true");
    expect(screen.getByRole("tabpanel")).toHaveTextContent("POST /api/v1/ingest/logs");

    await user.keyboard("{ArrowRight}");
    expect(dockerTab).toHaveFocus();
    expect(dockerTab).toHaveAttribute("aria-selected", "true");

    await user.keyboard("{ArrowUp}");
    expect(httpTab).toHaveFocus();
    expect(httpTab).toHaveAttribute("aria-selected", "true");

    await user.keyboard("{Home}");
    expect(dockerTab).toHaveFocus();
    expect(dockerTab).toHaveAttribute("aria-selected", "true");
  });
});
