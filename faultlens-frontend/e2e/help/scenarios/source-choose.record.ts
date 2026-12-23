import { captureHelp } from "../recorder";
import { createDemoUser } from "./demo";
import { openSources, sourcesUi } from "./sources";

captureHelp("source-choose", {
  setup: ({ api, locale }) => createDemoUser(api, locale),

  async open(page, user, t) {
    await openSources(page, user, t);
    const { add, dialog } = sourcesUi(page, t);
    await add.click();
    await dialog.waitFor();
  },

  async run({ page, t, mark }) {
    const { dialog, typeCard } = sourcesUi(page, t);
    await mark("what", dialog.getByText(t("sources.wizard.chooseType"), { exact: true }));
    await mark("pull", typeCard("SSH"));
    await mark("push", typeCard("HTTP"));
  },
});
