"use client";

import { useId, useRef, useState, type ReactNode } from "react";
import { useTranslations } from "next-intl";
import { Button } from "@/shared/components/ui/Button";
import { Input } from "@/shared/components/ui/Input";
import { Modal } from "@/shared/components/ui/Modal";
import { MemberErrorBanner } from "./MemberErrorBanner";

interface ActionDialogProps {
  isOpen: boolean;
  onClose: () => void;
  title: string;
  /** What the action does, in plain words. */
  description?: string;
  /** The effects, as a list or paragraphs. */
  children?: ReactNode;
  confirmLabel: string;
  /** Solid danger button (the destructive-action ladder) or the primary one. */
  destructive?: boolean;
  /** When set, the person has to type it back before the button works (closing an account). */
  typeToConfirm?: { text: string; label: string };
  /** Does the work; a rejection stays in the dialog with its own message and a retry where it helps. */
  onConfirm: () => Promise<unknown>;
}

/**
 * Confirmation of one action on a workspace, as the destructive-action ladder asks: an
 * `alertdialog` that states the outcome, a solid button, focus on "Cancel", the name typed back for
 * the heaviest ones. A failure is explained inside the dialog (not a toast that vanishes), and the
 * dialog stays open so the same action can be tried again.
 */
export function ActionDialog({
  isOpen,
  onClose,
  title,
  description,
  children,
  confirmLabel,
  destructive = true,
  typeToConfirm,
  onConfirm,
}: ActionDialogProps) {
  const tCommon = useTranslations("common");
  const cancelRef = useRef<HTMLButtonElement>(null);
  const inputId = useId();
  const effectsId = useId();
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const [typed, setTyped] = useState("");

  const confirmed = typeToConfirm === undefined || typed.trim() === typeToConfirm.text;

  const close = () => {
    setError(null);
    setTyped("");
    onClose();
  };

  const run = async () => {
    if (!confirmed || pending) return;
    setPending(true);
    setError(null);
    try {
      await onConfirm();
      close();
    } catch (failure) {
      setError(failure);
    } finally {
      setPending(false);
    }
  };

  return (
    <Modal
      isOpen={isOpen}
      onClose={pending ? () => {} : close}
      title={title}
      description={description}
      // The effects ("cannot be undone", what happens to their access) are part of the announcement.
      describedBy={children ? effectsId : undefined}
      size="md"
      role="alertdialog"
      initialFocus={cancelRef}
      showCloseButton={false}
      footer={
        <>
          <Button ref={cancelRef} variant="secondary" onClick={close} disabled={pending}>
            {tCommon("cancel")}
          </Button>
          <Button
            variant={destructive ? "danger" : "primary"}
            solid={destructive}
            disabled={!confirmed}
            loading={pending}
            onClick={() => void run()}
          >
            {confirmLabel}
          </Button>
        </>
      }
    >
      <form
        noValidate
        className="stack gap-4"
        onSubmit={(e) => {
          e.preventDefault();
          void run();
        }}
      >
        {children && <div id={effectsId}>{children}</div>}
        {typeToConfirm && (
          <Input
            id={inputId}
            label={typeToConfirm.label}
            value={typed}
            onChange={(e) => setTyped(e.target.value)}
            autoComplete="off"
            spellCheck={false}
          />
        )}
        <MemberErrorBanner error={error} onRetry={() => void run()} />
      </form>
    </Modal>
  );
}
