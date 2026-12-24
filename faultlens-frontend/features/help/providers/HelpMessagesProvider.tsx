"use client";

import { useMemo, type ReactNode } from "react";
import { NextIntlClientProvider, useLocale, useMessages, useTimeZone } from "next-intl";
import type { Messages } from "@/messages";

export interface HelpMessagesProviderProps {
  help: Messages["help"];
  children: ReactNode;
}

/**
 * Merges the server-loaded `help` namespace into the outer `next-intl` messages so pages outside
 * help-bearing layouts never pay for help copy. Nested `NextIntlClientProvider` replaces context
 * rather than merging, so the outer locale, messages, and time zone are carried forward here.
 */
export function HelpMessagesProvider({ help, children }: HelpMessagesProviderProps) {
  const locale = useLocale();
  const outerMessages = useMessages();
  const timeZone = useTimeZone();

  const messages = useMemo(() => ({ ...outerMessages, help }), [outerMessages, help]);

  return (
    <NextIntlClientProvider locale={locale} messages={messages} timeZone={timeZone}>
      {children}
    </NextIntlClientProvider>
  );
}
