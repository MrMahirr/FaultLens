"use client";

import { useMessages } from "next-intl";
import type { HelpTopicId, HelpTopicText } from "../types/help.types";

/**
 * Returns the localized text for a help topic from the active `next-intl` messages.
 * Help copy is plain text (no ICU placeholders) and is looked up by id under `help.topics`.
 */
export function useHelpTopic(id: HelpTopicId): HelpTopicText {
  return useMessages().help.topics[id];
}
