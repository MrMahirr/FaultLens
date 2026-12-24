import { useTranslations } from "next-intl";
import { getApiErrorCode } from "@/shared/api/errors";

/** Codes of the test-notification endpoints that have a text of their own. */
const TEST_ERROR_CODES = [
  "INVALID_SLACK_WEBHOOK",
  "SLACK_DELIVERY_FAILED",
  "MAIL_NOT_CONFIGURED",
  "EMAIL_MISSING",
  "EMAIL_NOT_VERIFIED",
  "EMAIL_DELIVERY_FAILED",
  "INVALID_WEBHOOK_URL",
  "WEBHOOK_DELIVERY_FAILED",
  "RATE_LIMITED",
] as const;

/**
 * The text of a failed test notification: ours for a known code, else the fallback. The server's
 * message is never shown because it is not in the interface language.
 */
export function useTestNotificationError() {
  const t = useTranslations("settings.notifications.testErrors");
  return (error: unknown, fallback: string): string => {
    const code = getApiErrorCode(error);
    const known = TEST_ERROR_CODES.find((candidate) => candidate === code);
    return known ? t(known) : fallback;
  };
}
