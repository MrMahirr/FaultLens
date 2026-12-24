import { render, screen } from "@/test/rtl";
import { describe, expect, it, vi } from "vitest";
import { SourceTypeSelectionStep } from "./SourceTypeSelectionStep";

const HOST_LABELS = ["Kubernetes", "Docker", "Yerel dosya"];

function renderStep(hostSourcesAllowed: boolean) {
  return render(
    <SourceTypeSelectionStep
      selectedType={null}
      onSelect={vi.fn()}
      hostSourcesAllowed={hostSourcesAllowed}
    />,
  );
}

describe("SourceTypeSelectionStep", () => {
  it("offers every type where host sources are permitted", () => {
    renderStep(true);
    expect(screen.getAllByRole("button")).toHaveLength(5);
    for (const label of HOST_LABELS) expect(screen.getByText(label)).toBeInTheDocument();
    expect(screen.queryByTestId("source-types-limited")).not.toBeInTheDocument();
  });

  it("hides the host types and says so calmly where they are not permitted", () => {
    renderStep(false);
    expect(screen.getAllByRole("button")).toHaveLength(2);
    expect(screen.getByText("SSH")).toBeInTheDocument();
    for (const label of HOST_LABELS) expect(screen.queryByText(label)).not.toBeInTheDocument();
    expect(screen.getByTestId("source-types-limited")).toHaveTextContent(
      "Diğer kaynak türleri bu çalışma alanında kullanılamıyor.",
    );
    expect(screen.queryByRole("link")).not.toBeInTheDocument();
  });
});
