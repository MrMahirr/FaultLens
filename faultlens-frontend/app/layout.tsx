import type { Metadata } from "next";
import { NextIntlClientProvider } from "next-intl";
import { getLocale, getMessages, getTimeZone, getTranslations } from "next-intl/server";
import { QueryProvider } from "@/shared/components/providers/QueryProvider";
import { SessionCacheReset } from "@/features/auth/components/SessionCacheReset";
import { ThemeProvider } from "@/shared/components/providers/ThemeProvider";
import { AppToaster } from "@/shared/components/feedback/AppToaster";
import { DEFAULT_THEME, THEME_BOOTSTRAP_SCRIPT } from "@/shared/lib/theme";
import type { Messages } from "@/messages";
import { fontVariables } from "./fonts";
import "./globals.css";

function withoutHelp(messages: Messages): Omit<Messages, "help"> {
  const copy: { help?: unknown } & Omit<Messages, "help"> = { ...messages };
  delete copy.help;
  return copy;
}

export async function generateMetadata(): Promise<Metadata> {
  const t = await getTranslations("meta");
  return {
    title: t("title"),
    description: t("description"),
    keywords: [
      "log analysis",
      "kubernetes",
      "monitoring",
      "error tracking",
      "deployment correlation",
    ],
  };
}

export default async function RootLayout({
  children,
}: Readonly<{
  children: React.ReactNode;
}>) {
  const [locale, messages, timeZone] = await Promise.all([
    getLocale(),
    getMessages(),
    getTimeZone(),
  ]);
  const rootMessages = withoutHelp(messages);

  return (
    <html
      lang={locale}
      data-theme={DEFAULT_THEME}
      data-motion="on"
      className={fontVariables}
      suppressHydrationWarning
    >
      <head>
        {/* Applies the stored theme/motion before first paint (no theme flash). */}
        <script dangerouslySetInnerHTML={{ __html: THEME_BOOTSTRAP_SCRIPT }} />
      </head>
      <body className="min-h-screen bg-bg-primary text-text-primary font-body antialiased">
        <NextIntlClientProvider locale={locale} messages={rootMessages} timeZone={timeZone}>
          <QueryProvider>
            <SessionCacheReset />
            <ThemeProvider>
              {children}
              <AppToaster />
            </ThemeProvider>
          </QueryProvider>
        </NextIntlClientProvider>
      </body>
    </html>
  );
}
