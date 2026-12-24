"use client";

import { useEffect, useRef } from "react";
import { useTranslations } from "next-intl";
import toast from "react-hot-toast";
import { AlertTriangle, Check, Copy } from "lucide-react";
import { Button } from "@/shared/components/ui/Button";

interface TemporaryPasswordRevealProps {
  username: string;
  password: string;
  onDone: () => void;
}

/**
 * The temporary password, shown once. Nothing here stores it: it lives in the state of the dialog
 * that made it and goes away with it (never a query key, a result, a log or a URL). The person
 * copies it and hands it over; it asks for a new one at the first sign-in.
 */
export function TemporaryPasswordReveal({
  username,
  password,
  onDone,
}: TemporaryPasswordRevealProps) {
  const t = useTranslations("members.password");
  const copyRef = useRef<HTMLButtonElement>(null);

  // The form that was focused is gone: keep the keyboard inside the dialog, on the thing to do.
  useEffect(() => {
    copyRef.current?.focus({ preventScroll: true });
  }, []);

  const copy = async () => {
    try {
      await navigator.clipboard.writeText(password);
      toast.success(t("copied"));
    } catch {
      // Clipboard unavailable (insecure context): the password stays selectable on screen.
      toast.error(t("copyFailed"));
    }
  };

  return (
    <div className="stack gap-4">
      <p className="small t3 row gap-2">
        <Check size={15} aria-hidden="true" />
        {t("username", { username })}
      </p>

      <div className="banner c-warn" role="alert">
        <AlertTriangle size={14} aria-hidden="true" />
        <p className="small">{t("warning")}</p>
      </div>

      <div className="field">
        <span className="label" id="temp-password-label">
          {t("label")}
        </span>
        <div className="flex items-stretch gap-2">
          <code
            className="code flex-1 break-all select-all"
            aria-labelledby="temp-password-label"
            data-testid="temporary-password"
          >
            {password}
          </code>
          <Button
            ref={copyRef}
            variant="secondary"
            icon={<Copy size={14} aria-hidden="true" />}
            onClick={() => void copy()}
          >
            {t("copy")}
          </Button>
        </div>
      </div>

      <div className="flex justify-end">
        <Button variant="primary" onClick={onDone}>
          {t("done")}
        </Button>
      </div>
    </div>
  );
}
