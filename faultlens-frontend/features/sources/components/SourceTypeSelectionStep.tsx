"use client";

import { useTranslations } from "next-intl";
import { Server, Terminal, Container, FileText, Send } from "lucide-react";
import { LogSourceType } from "@/shared/types/common.types";
import { cn } from "@/shared/lib/utils";
import { selectableSourceTypes } from "../lib/hostSources";

const SOURCE_TYPES = [
  { type: LogSourceType.KUBERNETES, icon: <Server size={20} /> },
  { type: LogSourceType.SSH, icon: <Terminal size={20} /> },
  { type: LogSourceType.DOCKER, icon: <Container size={20} /> },
  { type: LogSourceType.LOCAL_FILE, icon: <FileText size={20} /> },
  { type: LogSourceType.HTTP, icon: <Send size={20} /> },
] as const;

interface SourceTypeSelectionStepProps {
  selectedType: LogSourceType | null;
  onSelect: (type: LogSourceType) => void;
  /** Whether Docker, local file and Kubernetes sources may be added in this workspace. */
  hostSourcesAllowed: boolean;
}

export function SourceTypeSelectionStep({
  selectedType,
  onSelect,
  hostSourcesAllowed,
}: SourceTypeSelectionStepProps) {
  const t = useTranslations("sources");
  const offered = selectableSourceTypes(
    SOURCE_TYPES.map((item) => item.type),
    hostSourcesAllowed,
  );
  return (
    <fieldset className="swA">
      <legend className="label mb-2">{t("wizard.chooseType")}</legend>
      <div className="grid grid-cols-1 min-[420px]:grid-cols-2 gap-3">
        {SOURCE_TYPES.filter((item) => offered.includes(item.type)).map((item) => {
          const selected = selectedType === item.type;
          return (
            <button
              key={item.type}
              type="button"
              aria-pressed={selected}
              onClick={() => onSelect(item.type)}
              className={cn(
                "card hov p-4 flex flex-col items-start gap-2 text-left",
                // Selected: a signal ring, not just a slightly lighter border.
                selected && "bg-bg-glass-hover shadow-[0_0_0_1px_var(--signal-ink)]",
              )}
            >
              <span
                className={cn("inline-flex", selected ? "text-accent" : "t2")}
                aria-hidden="true"
              >
                {item.icon}
              </span>
              <span className="small font-medium">{t(`types.${item.type}`)}</span>
              <span className="xs t3">{t(`typeDescriptions.${item.type}`)}</span>
            </button>
          );
        })}
      </div>
      {!hostSourcesAllowed && (
        <p className="xs t3 mt-3 m-0" data-testid="source-types-limited">
          {t("wizard.limitedTypes")}
        </p>
      )}
    </fieldset>
  );
}
