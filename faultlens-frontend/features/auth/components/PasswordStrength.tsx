"use client";

import { useTranslations } from "next-intl";
import { Check, Circle } from "lucide-react";
import {
  MAX_PASSWORD_BYTES,
  MIN_PASSWORD_LENGTH,
  utf8ByteLength,
} from "@/features/auth/lib/validation";

type BaseRule = "length" | "maxBytes" | "case" | "digit" | "symbol";
type Rule = BaseRule | "different";

function evaluateRules(password: string, currentPassword?: string): Record<Rule, boolean> {
  const bytes = utf8ByteLength(password);
  return {
    length: password.length >= MIN_PASSWORD_LENGTH,
    maxBytes: password.length > 0 && bytes <= MAX_PASSWORD_BYTES,
    case: /[a-z]/.test(password) && /[A-Z]/.test(password),
    digit: /\d/.test(password),
    symbol: /[^A-Za-z0-9]/.test(password),
    different:
      currentPassword === undefined ? true : password.length > 0 && password !== currentPassword,
  };
}

/** 0–4: one point per guideline met beyond minimum/maximum length, 0 if invalid length/bytes. */
function strengthOf(rules: Record<Rule, boolean>, password: string): 0 | 1 | 2 | 3 | 4 {
  if (!rules.length || !rules.maxBytes) return 0;
  const score = [rules.case, rules.digit, rules.symbol, password.length >= 12].filter(
    Boolean,
  ).length;
  return Math.min(4, Math.max(1, score)) as 1 | 2 | 3 | 4;
}

const STRENGTH_COLOR = ["var(--crit)", "var(--crit)", "var(--warn)", "var(--ok)", "var(--ok)"];

interface PasswordStrengthProps {
  password: string;
  /** When set, includes the "different from current password" rule (ChangePasswordForm). */
  currentPassword?: string;
  /**
   * id of the rules list. Point the password input's `aria-describedby` at it: only the rules are
   * a description of the field, not the strength meter.
   */
  id?: string;
  /** Accessible label for the rules checklist. */
  ariaLabel?: string;
}

/**
 * Reusable password strength meter and live rules checklist (Instrument `.strength` + `.checklist`).
 *
 * Accessibility: every rule shows an icon AND a visually hidden "met / not met" text (never colour
 * alone); the strength level is announced by one persistent polite live node whose text only
 * changes when the level changes, while the visible strength text is hidden from assistive tech.
 */
export function PasswordStrength({
  password,
  currentPassword,
  id,
  ariaLabel,
}: PasswordStrengthProps) {
  const t = useTranslations("auth.changePassword");
  const rules = evaluateRules(password, currentPassword);
  const strength = strengthOf(rules, password);
  const visibleRules: Rule[] =
    currentPassword === undefined
      ? ["length", "maxBytes", "case", "digit", "symbol"]
      : ["length", "maxBytes", "case", "digit", "symbol", "different"];
  const strengthText = t("strength", { level: t(`levels.${strength}`) });

  return (
    <div className="stack gap-2">
      <span className="sr" role="status" aria-live="polite" aria-atomic="true">
        {password ? strengthText : ""}
      </span>
      {password && (
        <>
          <div
            className="strength"
            role="meter"
            aria-valuemin={0}
            aria-valuemax={4}
            aria-valuenow={strength}
            aria-label={strengthText}
          >
            {[1, 2, 3, 4].map((i) => (
              <i
                key={i}
                className={i <= strength ? "on" : undefined}
                style={i <= strength ? { ["--c" as string]: STRENGTH_COLOR[strength] } : undefined}
              />
            ))}
          </div>
          <p className="xs t3" aria-hidden="true">
            {strengthText}
          </p>
        </>
      )}
      <ul id={id} className="checklist" aria-label={ariaLabel ?? t("rulesLabel")}>
        {visibleRules.map((rule) => {
          const met = rules[rule];
          const Icon = met ? Check : Circle;
          return (
            <li key={rule} className={met ? "ok before:hidden" : "before:hidden"}>
              <Icon
                size={12}
                strokeWidth={met ? 3 : 2}
                className={met ? "text-[var(--ok)] shrink-0" : "shrink-0"}
                aria-hidden="true"
              />
              <span>{t(`rules.${rule}`)}</span>
              <span className="sr">{met ? t("rulesMet") : t("rulesNotMet")}</span>
            </li>
          );
        })}
      </ul>
    </div>
  );
}
