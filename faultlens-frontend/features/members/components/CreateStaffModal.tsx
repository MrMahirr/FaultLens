"use client";

import { useId, useState } from "react";
import { zodResolver } from "@hookform/resolvers/zod";
import { useForm } from "react-hook-form";
import { useTranslations } from "next-intl";
import toast from "react-hot-toast";
import { z } from "zod";
import { Button } from "@/shared/components/ui/Button";
import { Input } from "@/shared/components/ui/Input";
import { Modal } from "@/shared/components/ui/Modal";
import { isReservedUsername, USERNAME_PATTERN } from "@/features/auth/lib/validation";
import { HelpButton } from "@/features/help/components/HelpButton";
import type { Workspace } from "@/features/workspaces/types/workspace.types";
import { useCreateStaffMutation } from "../api/useMembers";
import { useProjectRoleSelection } from "../hooks/useProjectRoleSelection";
import { describeMemberError, memberErrorField } from "../lib/errors";
import { generateTemporaryPassword } from "../lib/temporaryPassword";
import type { AssignableRole } from "../types/member.types";
import { MemberErrorBanner } from "./MemberErrorBanner";
import { ProjectAccessEditor } from "./ProjectAccessEditor";
import { RoleSelect } from "./RoleSelect";
import { TemporaryPasswordReveal } from "./TemporaryPasswordReveal";

const schema = z.object({
  username: z
    .string()
    .trim()
    .min(1, "usernameRequired")
    .refine(
      (value) =>
        USERNAME_PATTERN.test(value.toLowerCase()) && !isReservedUsername(value.toLowerCase()),
      "usernameInvalid",
    ),
  email: z.union([z.literal(""), z.string().trim().email("emailInvalid")]),
});
type Values = z.input<typeof schema>;

interface CreateStaffModalProps {
  workspace: Workspace;
  isOpen: boolean;
  onClose: () => void;
}

/** What the success screen shows: the account and its password, held in this state only. */
interface Created {
  username: string;
  password: string;
}

/**
 * A staff account of a company workspace. The temporary password is made in the browser when the
 * form is sent, handed to the API, and shown once on the success screen with a copy button. It is
 * kept in this dialog's state only and goes when the dialog closes: never a query key, a result, a
 * log or a URL, and the mutation that carried it is dropped as soon as it settles.
 */
export function CreateStaffModal({ workspace, isOpen, onClose }: CreateStaffModalProps) {
  const t = useTranslations("members.createStaff");
  const tPassword = useTranslations("members.password");
  const tErrors = useTranslations("members.errors");
  const tToast = useTranslations("members.toast");
  const tCommon = useTranslations("common");
  const create = useCreateStaffMutation();
  const formId = useId();
  const [role, setRole] = useState<AssignableRole>("MEMBER");
  const { projectRoles, setProjectRoles } = useProjectRoleSelection(workspace.projects);
  const [created, setCreated] = useState<Created | null>(null);
  const [failure, setFailure] = useState<unknown>(null);

  const {
    register,
    handleSubmit,
    reset,
    setError,
    formState: { errors },
  } = useForm<Values>({
    resolver: zodResolver(schema),
    defaultValues: { username: "", email: "" },
  });

  const close = () => {
    reset();
    setRole("MEMBER");
    setProjectRoles([]);
    setCreated(null);
    setFailure(null);
    create.reset();
    onClose();
  };

  const submit = handleSubmit((values) => {
    const username = values.username.trim().toLowerCase();
    const email = values.email.trim();
    const temporaryPassword = generateTemporaryPassword();
    setFailure(null);
    create.mutate(
      {
        workspaceId: workspace.id,
        input: {
          username,
          ...(email ? { email } : {}),
          role,
          projectRoles: role === "MEMBER" ? projectRoles : [],
          temporaryPassword,
        },
      },
      {
        onSuccess: () => {
          setCreated({ username, password: temporaryPassword });
          // The variables carried the password: do not keep the mutation for it.
          create.reset();
          toast.success(tToast("staffCreated"));
        },
        onError: (error) => {
          // The variables carried the password: do not keep the failed mutation for it either.
          create.reset();
          const field = memberErrorField(error);
          if (field) {
            const info = describeMemberError(error);
            setError(
              field,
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

  const fieldError = (name: keyof Values) => {
    const error = errors[name];
    if (!error?.message) return undefined;
    return error.type === "server" ? error.message : t(error.message as "usernameRequired");
  };

  return (
    <Modal
      isOpen={isOpen}
      onClose={create.isPending ? () => {} : close}
      title={created ? tPassword("readyTitle", { name: created.username }) : t("title")}
      help={created ? undefined : <HelpButton topic="staff-create" />}
      description={created ? undefined : t("description")}
      size="lg"
      // The password is shown once: only the button below closes the screen it is on.
      showCloseButton={created === null}
      closeOnBackdrop={created === null}
      closeOnEsc={created === null}
      footer={
        created ? undefined : (
          <>
            <Button variant="secondary" onClick={close} disabled={create.isPending}>
              {tCommon("cancel")}
            </Button>
            <Button type="submit" form={formId} variant="primary" loading={create.isPending}>
              {t("submit")}
            </Button>
          </>
        )
      }
    >
      {created ? (
        <TemporaryPasswordReveal
          username={created.username}
          password={created.password}
          onDone={close}
        />
      ) : (
        <form id={formId} noValidate onSubmit={submit} className="stack gap-4">
          <Input
            label={t("username")}
            hint={t("usernameHint")}
            autoComplete="off"
            autoCapitalize="none"
            spellCheck={false}
            autoFocus
            required
            error={fieldError("username")}
            {...register("username")}
          />
          <Input
            label={t("email")}
            hint={t("emailHint")}
            type="email"
            autoComplete="off"
            autoCapitalize="none"
            spellCheck={false}
            error={fieldError("email")}
            {...register("email")}
          />
          <RoleSelect value={role} onChange={setRole} />
          <ProjectAccessEditor
            projects={workspace.projects}
            value={projectRoles}
            onChange={setProjectRoles}
            role={role}
          />
          <div className="stack gap-1">
            <p className="label">{t("passwordTitle")}</p>
            <p className="xs t3">{t("passwordNote")}</p>
          </div>
          <MemberErrorBanner error={failure} onRetry={() => void submit()} />
        </form>
      )}
    </Modal>
  );
}
