import { expect } from "@playwright/test";
import type { Locale } from "../../../i18n/config";
import { recordHelp } from "../recorder";
import { createDemoUser } from "./demo";

const PROJECT: Record<Locale, string> = { tr: "Mobil Uygulama", en: "Mobile App" };

recordHelp("project-create", {
  setup: ({ api, locale }) => createDemoUser(api, locale),

  async open(page, user, t) {
    await page.goto(`/w/${user.workspace.slug}/settings/projects`);
    await expect(
      page.getByRole("region", { name: t("workspaces.settings.projects.title"), exact: true }),
    ).toContainText(user.project.name);
  },

  async run({ page, locale, t, user, step, point, type, pause }) {
    const list = page.getByRole("region", {
      name: t("workspaces.settings.projects.title"),
      exact: true,
    });
    const create = list.getByRole("button", {
      name: t("workspaces.settings.projects.create"),
      exact: true,
    });
    const dialog = page.getByRole("dialog", { name: t("workspaces.createProject.title") });
    const name = dialog.getByLabel(t("workspaces.createProject.name"), { exact: true });
    const slug = dialog.getByLabel(t("workspaces.createProject.slug"), { exact: true });
    const submit = dialog.getByRole("button", {
      name: t("workspaces.createProject.submit"),
      exact: true,
    });

    const tab = page
      .getByRole("navigation", { name: t("workspaces.settings.sections") })
      .getByRole("link")
      .filter({ hasText: t("workspaces.settings.tabs.projects") });

    await step("why", list.getByRole("listitem").filter({ hasText: user.project.name }), 5_100);
    await point(tab);
    await pause(2_300);

    await step("open", create, 3_500);
    await create.click();
    // The step takes the focus away, and an empty field would then complain: start typing first.
    const [first, ...rest] = PROJECT[locale];
    await type(name, first);

    await step("name", name, 600);
    // Focusing again puts the caret at the start.
    await name.press("End");
    await type(name, rest.join(""));
    await expect(name).toHaveValue(PROJECT[locale]);
    await pause(1_000);
    await point(slug);
    await pause(2_500);

    await step("save", submit, 2_000);
    await submit.click();
    await expect(dialog).toBeHidden();
    await page.waitForURL(/\/p\/[^/]+\/dashboard$/);
    const switcher = page.getByRole("button", { name: PROJECT[locale] }).first();
    await expect(switcher).toBeVisible();
    await point(switcher);
    await pause(2_300);
  },
});
