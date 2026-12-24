import { useEffect } from "react";
import {
  NextIntlClientProvider,
  useLocale,
  useMessages,
  useTimeZone,
  useTranslations,
} from "next-intl";
import { describe, expect, it, vi } from "vitest";
import type { Locale } from "@/i18n/config";
import { MESSAGES, type Messages } from "@/messages";
import { render, screen } from "@/test/rtl";
import { useHelpTopic } from "../hooks/useHelpTopic";
import { getHelpMessages } from "../lib/helpMessages";
import { HelpMessagesProvider } from "./HelpMessagesProvider";

let mockedLocale: Locale = "tr";

vi.mock("next-intl/server", () => ({
  getLocale: vi.fn(async () => mockedLocale),
}));

function stripHelp(messages: Messages): Omit<Messages, "help"> {
  const copy: { help?: unknown } & Omit<Messages, "help"> = { ...messages };
  delete copy.help;
  return copy;
}

describe("HelpMessagesProvider", () => {
  it("merges help into outer messages while keeping outer namespaces, locale, timeZone", () => {
    const outerTr = stripHelp(MESSAGES.tr);

    function OuterProbe() {
      const messages = useMessages();
      return <span data-testid="outer-has-help">{String("help" in messages)}</span>;
    }

    function InnerProbe() {
      const tCommon = useTranslations("common");
      const tHelp = useTranslations("help.ui");
      const topic = useHelpTopic("alarm-rule");
      const locale = useLocale();
      const timeZone = useTimeZone();
      return (
        <div>
          <span data-testid="common">{tCommon("save")}</span>
          <span data-testid="help-close">{tHelp("close")}</span>
          <span data-testid="help-topic">{topic.title}</span>
          <span data-testid="meta">
            {locale}:{timeZone}
          </span>
        </div>
      );
    }

    render(
      <NextIntlClientProvider locale="tr" messages={outerTr} timeZone="Europe/Istanbul">
        <OuterProbe />
        <HelpMessagesProvider help={MESSAGES.tr.help}>
          <InnerProbe />
        </HelpMessagesProvider>
      </NextIntlClientProvider>,
    );

    expect(screen.getByTestId("outer-has-help")).toHaveTextContent("false");
    expect(screen.getByTestId("common")).toHaveTextContent(MESSAGES.tr.common.save);
    expect(screen.getByTestId("help-close")).toHaveTextContent(MESSAGES.tr.help.ui.close);
    expect(screen.getByTestId("help-topic")).toHaveTextContent(
      MESSAGES.tr.help.topics["alarm-rule"].title,
    );
    expect(screen.getByTestId("meta")).toHaveTextContent("tr:Europe/Istanbul");
  });

  it("updates both outer and help messages when the language switches", () => {
    const outerTr = stripHelp(MESSAGES.tr);
    const outerEn = stripHelp(MESSAGES.en);

    function Probe() {
      const tCommon = useTranslations("common");
      const topic = useHelpTopic("alarm-rule");
      const locale = useLocale();
      return (
        <p data-testid="copy">
          {locale}|{tCommon("save")}|{topic.title}
        </p>
      );
    }

    const { rerender } = render(
      <NextIntlClientProvider locale="tr" messages={outerTr} timeZone="Europe/Istanbul">
        <HelpMessagesProvider help={MESSAGES.tr.help}>
          <Probe />
        </HelpMessagesProvider>
      </NextIntlClientProvider>,
    );

    expect(screen.getByTestId("copy")).toHaveTextContent(
      `tr|${MESSAGES.tr.common.save}|${MESSAGES.tr.help.topics["alarm-rule"].title}`,
    );

    rerender(
      <NextIntlClientProvider locale="en" messages={outerEn} timeZone="Europe/Istanbul">
        <HelpMessagesProvider help={MESSAGES.en.help}>
          <Probe />
        </HelpMessagesProvider>
      </NextIntlClientProvider>,
    );

    expect(screen.getByTestId("copy")).toHaveTextContent(
      `en|${MESSAGES.en.common.save}|${MESSAGES.en.help.topics["alarm-rule"].title}`,
    );
  });

  it("memoises the merged messages object when outer messages and help do not change", () => {
    const outerTr = stripHelp(MESSAGES.tr);
    const seen = new Map<number, unknown>();
    const record = (tick: number, value: unknown) => {
      seen.set(tick, value);
    };

    function RefProbe({
      tick,
      onRead,
    }: {
      tick: number;
      onRead: (tick: number, value: unknown) => void;
    }) {
      const messages = useMessages();
      useEffect(() => {
        onRead(tick, messages);
      }, [messages, tick, onRead]);
      return <span data-testid="tick">{tick}</span>;
    }

    const { rerender } = render(
      <NextIntlClientProvider locale="tr" messages={outerTr} timeZone="Europe/Istanbul">
        <HelpMessagesProvider help={MESSAGES.tr.help}>
          <RefProbe tick={1} onRead={record} />
        </HelpMessagesProvider>
      </NextIntlClientProvider>,
    );

    rerender(
      <NextIntlClientProvider locale="tr" messages={outerTr} timeZone="Europe/Istanbul">
        <HelpMessagesProvider help={MESSAGES.tr.help}>
          <RefProbe tick={2} onRead={record} />
        </HelpMessagesProvider>
      </NextIntlClientProvider>,
    );

    expect(seen.size).toBe(2);
    expect(seen.get(2)).toBe(seen.get(1));
  });
});

describe("getHelpMessages", () => {
  it.each(["tr", "en"] as const)("loads only the help namespace for %s", async (locale) => {
    mockedLocale = locale;
    const help = await getHelpMessages();
    expect(help).toEqual(MESSAGES[locale].help);
  });
});
