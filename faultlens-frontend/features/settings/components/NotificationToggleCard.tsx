"use client";

import React from "react";
import { Switch } from "@/shared/components/ui/Switch";

interface NotificationToggleCardProps {
  id: string;
  title: string;
  description: string;
  icon: React.ReactNode;
  /** Optional help trigger rendered beside the heading, outside `<h3>`. */
  help?: React.ReactNode;
  enabled: boolean;
  /** Keeps the settings body visible even when disabled (e.g. an unreadable secret warning). */
  forceExpanded?: boolean;
  onToggle: () => void;
  children?: React.ReactNode;
}

/** A notification channel: switch row, plus its settings while enabled. */
export function NotificationToggleCard({
  id,
  title,
  description,
  icon,
  help,
  enabled,
  forceExpanded = false,
  onToggle,
  children,
}: NotificationToggleCardProps) {
  const hasChildren = React.Children.count(children) > 0;
  const titleId = `channel-${id}-title`;

  return (
    <section className="card" aria-labelledby={titleId}>
      <div className="between p-4">
        <div className="flex items-start gap-3 min-w-0 flex-1">
          <span
            className="w-8 h-8 rounded-md well grid place-items-center t2 shrink-0"
            aria-hidden="true"
          >
            {icon}
          </span>
          <div className="min-w-0">
            <div className="flex items-center gap-1.5">
              <h3 id={titleId} className="h3 min-w-0 break-words">
                {title}
              </h3>
              {/* Negative margin keeps the 40 px button at <=760 px from inflating the title row. */}
              {help && <span className="-my-2 inline-flex shrink-0">{help}</span>}
            </div>
            <p id={`channel-${id}-desc`} className="xs t3 mt-0.5">
              {description}
            </p>
          </div>
        </div>

        <Switch
          checked={enabled}
          onCheckedChange={onToggle}
          aria-labelledby={titleId}
          aria-describedby={`channel-${id}-desc`}
        />
      </div>

      {(enabled || forceExpanded) && hasChildren && (
        <div className="px-4 pb-4 pt-3 border-t border-border-default stack gap-3 swA">
          {children}
        </div>
      )}
    </section>
  );
}
