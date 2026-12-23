import { describe, expect, it } from "vitest";
import { LogSourceType } from "@/shared/types/common.types";
import { sourceWizardHelpTopic } from "./sourceHelpTopic";

describe("sourceWizardHelpTopic", () => {
  it("returns source-choose on step 1 initially and when going back after picking a type", () => {
    expect(sourceWizardHelpTopic(1, null)).toBe("source-choose");
    for (const type of Object.values(LogSourceType)) {
      expect(sourceWizardHelpTopic(1, type), `back to step 1 from ${type}`).toBe("source-choose");
    }
  });

  it("maps HTTP to source-http across settings, test, ingest setup, and edit steps", () => {
    expect(sourceWizardHelpTopic(2, LogSourceType.HTTP)).toBe("source-http");
    expect(sourceWizardHelpTopic(3, LogSourceType.HTTP)).toBe("source-http");
    expect(sourceWizardHelpTopic(4, LogSourceType.HTTP)).toBe("source-http");
  });

  it("maps SSH to source-ssh across settings, test, and edit steps", () => {
    expect(sourceWizardHelpTopic(2, LogSourceType.SSH)).toBe("source-ssh");
    expect(sourceWizardHelpTopic(3, LogSourceType.SSH)).toBe("source-ssh");
  });

  it("maps host source types (Docker, Kubernetes, local file) to source-host", () => {
    const hostTypes = [
      LogSourceType.DOCKER,
      LogSourceType.KUBERNETES,
      LogSourceType.LOCAL_FILE,
    ] as const;
    for (const type of hostTypes) {
      expect(sourceWizardHelpTopic(2, type), `${type} step 2`).toBe("source-host");
      expect(sourceWizardHelpTopic(3, type), `${type} step 3`).toBe("source-host");
    }
  });

  it("falls back to source-choose for missing or unknown types on later steps", () => {
    expect(sourceWizardHelpTopic(2, null)).toBe("source-choose");
    expect(sourceWizardHelpTopic(2, LogSourceType.CICD)).toBe("source-choose");
    expect(sourceWizardHelpTopic(3, "UNKNOWN" as LogSourceType)).toBe("source-choose");
  });
});
