import type { HelpTopicId } from "@/features/help/types/help.types";
import { LogSourceType } from "@/shared/types/common.types";
import { isHostSourceType } from "./hostSources";

/**
 * Maps the source wizard's current step and selected type to its contextual help topic.
 * Step 1 always explains how to pick a source type; later steps open the selected type's guide.
 */
export function sourceWizardHelpTopic(
  step: number,
  selectedType: LogSourceType | null,
): HelpTopicId {
  if (step <= 1 || selectedType === null) return "source-choose";
  if (selectedType === LogSourceType.HTTP) return "source-http";
  if (selectedType === LogSourceType.SSH) return "source-ssh";
  if (isHostSourceType(selectedType)) return "source-host";
  return "source-choose";
}
