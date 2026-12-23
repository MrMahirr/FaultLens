import { useState, useEffect, useRef } from "react";
import { apiClient } from "@/shared/api/client";
import { Endpoints } from "@/shared/api/endpoints";
import toast from "react-hot-toast";
import { useTranslations } from "next-intl";
import { getApiErrorMessage } from "@/shared/api/errors";

/** What the user edits (backend UpdateNotificationRequest). */
export interface NotificationState {
  emailEnabled: boolean;
  slackEnabled: boolean;
  slackWebhook: string | null;
  webhookEnabled: boolean;
  webhookUrl: string | null;
  pushEnabled: boolean;
  mobileEnabled: boolean;
}

/** Read-only facts returned alongside the preferences. */
export interface EmailStatus {
  /** Profile address alarm e-mails go to. */
  email: string | null;
  /** Whether the server has SMTP configured (SMTP_HOST). */
  emailAvailable: boolean;
  /** Whether the profile address is verified (alarms are only sent to verified addresses). */
  emailVerified: boolean;
}

/** Whether encrypted webhook addresses could not be decrypted on the backend (P11 / 22A). */
export interface WebhookUnreadableStatus {
  slackWebhookUnreadable: boolean;
  webhookUrlUnreadable: boolean;
}

/** Full GET/PUT response shape (backend NotificationSettingsResponse). */
export type NotificationSettingsResponseDto = NotificationState &
  EmailStatus &
  WebhookUnreadableStatus;

export type ToggleField =
  "emailEnabled" | "slackEnabled" | "webhookEnabled" | "pushEnabled" | "mobileEnabled";

export type WebhookField = "slackWebhook" | "webhookUrl";

const DEFAULT_STATE: NotificationState = {
  emailEnabled: true,
  slackEnabled: false,
  slackWebhook: null,
  webhookEnabled: false,
  webhookUrl: null,
  pushEnabled: false,
  mobileEnabled: false,
};

const DEFAULT_UNREADABLE: WebhookUnreadableStatus = {
  slackWebhookUnreadable: false,
  webhookUrlUnreadable: false,
};

type NotificationResponse = Partial<NotificationSettingsResponseDto>;

function toState(data: NotificationResponse): NotificationState {
  return {
    emailEnabled: data.emailEnabled ?? true,
    slackEnabled: data.slackEnabled ?? false,
    slackWebhook: data.slackWebhook ?? null,
    webhookEnabled: data.webhookEnabled ?? false,
    webhookUrl: data.webhookUrl ?? null,
    pushEnabled: data.pushEnabled ?? false,
    mobileEnabled: data.mobileEnabled ?? false,
  };
}

function toStatus(data: NotificationResponse): EmailStatus {
  return {
    email: data.email ?? null,
    emailAvailable: data.emailAvailable ?? false,
    emailVerified: data.emailVerified ?? false,
  };
}

function toUnreadable(data: NotificationResponse): WebhookUnreadableStatus {
  return {
    slackWebhookUnreadable: data.slackWebhookUnreadable ?? false,
    webhookUrlUnreadable: data.webhookUrlUnreadable ?? false,
  };
}

export function useNotificationSettings() {
  const t = useTranslations("settings.notifications");
  const [settings, setSettings] = useState<NotificationState>(DEFAULT_STATE);
  const serverSettingsRef = useRef<NotificationState>(DEFAULT_STATE);
  const [emailStatus, setEmailStatus] = useState<EmailStatus>({
    email: null,
    emailAvailable: false,
    emailVerified: false,
  });
  const [unreadableStatus, setUnreadableStatus] =
    useState<WebhookUnreadableStatus>(DEFAULT_UNREADABLE);
  const [isLoading, setIsLoading] = useState(true);
  const [isSaving, setIsSaving] = useState(false);
  const [isToggling, setIsToggling] = useState(false);
  const [clearingField, setClearingField] = useState<WebhookField | null>(null);
  const isSavingRef = useRef(false);
  const isTogglingRef = useRef(false);
  const clearingFieldRef = useRef<WebhookField | null>(null);

  const hasInFlightMutation = () =>
    isSavingRef.current || isTogglingRef.current || clearingFieldRef.current !== null;

  const apply = (data: NotificationResponse | undefined) => {
    if (!data) return;
    const next = toState(data);
    serverSettingsRef.current = next;
    setSettings(next);
    setEmailStatus(toStatus(data));
    setUnreadableStatus(toUnreadable(data));
  };

  // Load once on mount. State is only set in the promise callbacks, and not at
  // all after unmount.
  useEffect(() => {
    let active = true;
    apiClient
      .get(Endpoints.SETTINGS.NOTIFICATIONS)
      .then((response) => {
        const data: NotificationResponse | undefined = response.data?.data;
        if (active && data) {
          const next = toState(data);
          serverSettingsRef.current = next;
          setSettings(next);
          setEmailStatus(toStatus(data));
          setUnreadableStatus(toUnreadable(data));
        }
      })
      .catch(() => {
        // Fallback to defaults if API is unavailable
      })
      .finally(() => {
        if (active) setIsLoading(false);
      });
    return () => {
      active = false;
    };
  }, []);

  /**
   * Flips a single channel toggle and persists non-webhook fields from the current intended state,
   * while sending `null` for both webhook fields (keep) so unsaved local webhook text or emptied
   * inputs are never leaked or cleared.
   */
  const toggleOption = async (field: ToggleField) => {
    if (hasInFlightMutation()) return;
    const previousValue = settings[field];
    const nextSettings: NotificationState = { ...settings, [field]: !previousValue };
    const payload: NotificationState = {
      ...nextSettings,
      slackWebhook: null,
      webhookUrl: null,
    };

    isTogglingRef.current = true;
    setIsToggling(true);
    setSettings(nextSettings);

    try {
      const response = await apiClient.put(Endpoints.SETTINGS.NOTIFICATIONS, payload);
      const data: NotificationResponse | undefined = response.data?.data;
      if (data) {
        const next = toState(data);
        serverSettingsRef.current = next;
        setSettings((current) => ({
          ...next,
          slackWebhook: current.slackWebhook,
          webhookUrl: current.webhookUrl,
        }));
        setEmailStatus(toStatus(data));
        setUnreadableStatus(toUnreadable(data));
      }
      toast.success(t("toggled"));
    } catch (err) {
      toast.error(getApiErrorMessage(err, t("saveFailed")));
      setSettings((current) => ({ ...current, [field]: previousValue }));
    } finally {
      isTogglingRef.current = false;
      setIsToggling(false);
    }
  };

  const handleSave = async () => {
    if (hasInFlightMutation()) return;
    isSavingRef.current = true;
    setIsSaving(true);
    try {
      const response = await apiClient.put(Endpoints.SETTINGS.NOTIFICATIONS, settings);
      apply(response.data?.data);
      toast.success(t("saved"));
    } catch (err) {
      toast.error(getApiErrorMessage(err, t("saveFailed")));
    } finally {
      isSavingRef.current = false;
      setIsSaving(false);
    }
  };

  /**
   * Sends an explicit empty string `""` for `field` so the backend clears the stored value
   * (readable or unreadable) and resets its unreadable flag, while sending `null` for the other
   * webhook field (preserving its saved value) and the last known server state for all non-webhook
   * fields so unsaved local drafts are never leaked.
   */
  const clearWebhook = async (field: WebhookField) => {
    if (hasInFlightMutation()) return;
    clearingFieldRef.current = field;
    setClearingField(field);
    try {
      const otherField: WebhookField = field === "slackWebhook" ? "webhookUrl" : "slackWebhook";
      const payload: NotificationState = {
        ...serverSettingsRef.current,
        [field]: "",
        [otherField]: null,
      };
      const response = await apiClient.put(Endpoints.SETTINGS.NOTIFICATIONS, payload);
      const data: NotificationResponse | undefined = response.data?.data;
      if (data) {
        const next = toState(data);
        serverSettingsRef.current = next;
        setSettings((current) => ({ ...current, [field]: next[field] }));
        setEmailStatus(toStatus(data));
        setUnreadableStatus(toUnreadable(data));
      }
      toast.success(t("unreadable.removed"));
    } catch (err) {
      toast.error(getApiErrorMessage(err, t("unreadable.removeFailed")));
    } finally {
      clearingFieldRef.current = null;
      setClearingField(null);
    }
  };

  return {
    settings,
    setSettings,
    emailStatus,
    unreadableStatus,
    isLoading,
    isSaving,
    isToggling,
    clearingField,
    toggleOption,
    handleSave,
    clearWebhook,
  };
}
