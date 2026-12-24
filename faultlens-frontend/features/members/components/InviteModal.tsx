"use client";

import { useId, useState } from "react";
import { zodResolver } from "@hookform/resolvers/zod";
import { useForm } from "react-hook-form";
import { useLocale, useTranslations } from "next-intl";
import toast from "react-hot-toast";
import { z } from "zod";
import { Button } from "@/shared/components/ui/Button";
import { Input } from "@/shared/components/ui/Input";
import { Modal } from "@/shared/components/ui/Modal";
import { HelpButton } from "@/features/help/components/HelpButton";
import type { Workspace } from "@/features/workspaces/types/workspace.types";
import { useCreateInvitationMutation } from "../api/useMembers";
import { useProjectRoleSelection } from "../hooks/useProjectRoleSelection";
import { describeMemberError, memberErrorField } from "../lib/errors";
import type { AssignableRole } from "../types/member.types";
import { MemberErrorBanner } from "./MemberErrorBanner";
import { ProjectAccessEditor } from "./ProjectAccessEditor";
import { RoleSelect } from "./RoleSelect";

const schema = z.object({
  email: z.string().trim().min(1, "emailRequired").email("emailInvalid"),
});
type Values = z.input<typeof schema>;

interface InviteModalProps {
  workspace: Workspace;
  isOpen: boolean;
  onClose: () => void;
}

/**
 * Invites an address by e-mail: role, project access and the language of the mail. Works in
 * personal and company workspaces. The answer carries no token; the link is only in the mail.
 */
export function InviteModal({ workspace, isOpen, onClose }: InviteModalProps) {
  const t = useTranslations("members.invite");
  const tErrors = useTranslations("members.errors");
  const tCommon = useTranslations("common");
  const uiLocale = useLocale();
  const invite = useCreateInvitationMutation();
  const formId = useId();
  const localeId = useId();
  const [role, setRole] = useState<AssignableRole>("MEMBER");
  const { projectRoles, setProjectRoles } = useProjectRoleSelection(workspace.projects);
  const [mailLocale, setMailLocale] = useState(uiLocale === "en" ? "en" : "tr");
  const [failure, setFailure] = useState<unknown>(null);

  const {
    register,
    handleSubmit,
    reset,
    setError,
    formState: { errors },
  } = useForm<Values>({ resolver: zodResolver(schema), defaultValues: { email: "" } });

  const close = () => {
    reset();
    setRole("MEMBER");
    setProjectRoles([]);
    setFailure(null);
    invite.reset();
    onClose();
  };

  const submit = handleSubmit((values) => {
    const email = values.email.trim();
    setFailure(null);
    invite.mutate(
      {
        workspaceId: workspace.id,
        input: {
          email,
          role,
          projectRoles: role === "MEMBER" ? projectRoles : [],
          locale: mailLocale,
        },
      },
      {
        onSuccess: () => {
          toast.success(t("sent", { email }));
          close();
        },
        onError: (error) => {
          if (memberErrorField(error) === "email") {
            const info = describeMemberError(error);
            setError(
              "email",
              { type: "server", message: tErrors(info.key, info.values) },
              { shouldFocus: true },
            );
          } else {
            setFailure(error);
          }
        },
      },
    );
  });

  const emailError = errors.email?.message
    ? errors.email.type === "server"
      ? errors.email.message
      : t(errors.email.message as "emailRequired")
    : undefined;

  return (
    <Modal
      isOpen={isOpen}
      onClose={invite.isPending ? () => {} : close}
      title={workspace.type === "PERSONAL" ? t("titlePersonal") : t("title")}
      help={<HelpButton topic="member-invite" />}
      description={t("description")}
      size="lg"
      footer={
        <>
          <Button variant="secondary" onClick={close} disabled={invite.isPending}>
            {tCommon("cancel")}
          </Button>
          <Button type="submit" form={formId} variant="primary" loading={invite.isPending}>
            {t("submit")}
          </Button>
        </>
      }
    >
      <form id={formId} noValidate onSubmit={submit} className="stack gap-4">
        <Input
          label={t("email")}
          hint={t("emailHint")}
          type="email"
          autoComplete="off"
          autoCapitalize="none"
          spellCheck={false}
          autoFocus
          required
          error={emailError}
          {...register("email")}
        />
        <RoleSelect value={role} onChange={setRole} />
        <ProjectAccessEditor
          projects={workspace.projects}
          value={projectRoles}
          onChange={setProjectRoles}
          role={role}
        />
        <div className="field">
          <label htmlFor={localeId} className="label">
            {t("locale")}
          </label>
          <select
            id={localeId}
            className="input"
            value={mailLocale}
            onChange={(e) => setMailLocale(e.target.value)}
          >
            <option value="tr">{t("localeTr")}</option>
            <option value="en">{t("localeEn")}</option>
          </select>
        </div>
        <MemberErrorBanner error={failure} onRetry={() => void submit()} />
      </form>
    </Modal>
  );
}
