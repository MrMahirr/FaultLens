import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { screen, waitFor } from "@/test/rtl";
import { API, fail, ok, server } from "@/test/msw/server";
import { renderWithQuery, signInAs } from "@/test/utils";
import { DeleteProjectDialog } from "./DeleteProjectDialog";

const project = { id: 102, slug: "web", name: "Web App", role: "ADMIN" as const };

function captureDelete(response: () => Response) {
  const seen: Array<{ confirmName: string | null }> = [];
  server.use(
    http.delete(`${API}/projects/102`, ({ request }) => {
      seen.push({ confirmName: new URL(request.url).searchParams.get("confirm_name") });
      return response();
    }),
    http.get(`${API}/workspaces`, () => HttpResponse.json(ok([]))),
  );
  return seen;
}

function renderDialog(onClose = vi.fn()) {
  renderWithQuery(<DeleteProjectDialog project={project} onClose={onClose} />);
  return { onClose, user: userEvent.setup() };
}

describe("DeleteProjectDialog", () => {
  beforeEach(() => signInAs("ADMIN", "alice"));

  it("is an alert dialog that focuses Cancel and keeps Delete off until the name is typed", async () => {
    const { user } = renderDialog();

    const dialog = await screen.findByRole("alertdialog", { name: /Web App/ });
    expect(dialog).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Vazgeç" })).toHaveFocus();
    const confirm = screen.getByRole("button", { name: "Projeyi sil" });
    expect(confirm).toBeDisabled();

    const input = screen.getByLabelText(/Onaylamak için proje adını yazın/);
    await user.type(input, "web app");
    expect(confirm).toBeDisabled(); // the name is case sensitive

    await user.clear(input);
    await user.type(input, "Web App");
    expect(confirm).toBeEnabled();
  });

  it("sends the typed name with the delete and closes", async () => {
    const seen = captureDelete(() => new HttpResponse(null, { status: 204 }));
    const { user, onClose } = renderDialog();

    await user.type(await screen.findByLabelText(/Onaylamak için/), "Web App");
    await user.click(screen.getByRole("button", { name: "Projeyi sil" }));

    await waitFor(() => expect(onClose).toHaveBeenCalled());
    expect(seen).toEqual([{ confirmName: "Web App" }]);
  });

  it("does not delete on Cancel", async () => {
    const seen = captureDelete(() => new HttpResponse(null, { status: 204 }));
    const { user, onClose } = renderDialog();

    await user.type(await screen.findByLabelText(/Onaylamak için/), "Web App");
    await user.click(screen.getByRole("button", { name: "Vazgeç" }));

    expect(onClose).toHaveBeenCalled();
    expect(seen).toEqual([]);
  });

  it("explains LAST_PROJECT inside the dialog and stays open", async () => {
    captureDelete(() =>
      HttpResponse.json(fail("LAST_PROJECT", "A workspace keeps at least one project"), {
        status: 409,
      }),
    );
    const { user, onClose } = renderDialog();

    await user.type(await screen.findByLabelText(/Onaylamak için/), "Web App");
    await user.click(screen.getByRole("button", { name: "Projeyi sil" }));

    expect(
      await screen.findByText(/Bir çalışma alanının son projesi silinemez/),
    ).toBeInTheDocument();
    expect(onClose).not.toHaveBeenCalled();
  });

  it("explains DEFAULT_PROJECT inside the dialog and stays open", async () => {
    captureDelete(() =>
      HttpResponse.json(fail("DEFAULT_PROJECT", "The default project cannot be deleted"), {
        status: 409,
      }),
    );
    const { user, onClose } = renderDialog();

    await user.type(await screen.findByLabelText(/Onaylamak için/), "Web App");
    await user.click(screen.getByRole("button", { name: "Projeyi sil" }));

    expect(await screen.findByText("Kurulumun varsayılan projesi silinemez.")).toBeInTheDocument();
    expect(onClose).not.toHaveBeenCalled();
  });

  it("shows the server's mismatch refusal under the field", async () => {
    captureDelete(() =>
      HttpResponse.json(fail("CONFIRMATION_MISMATCH", "name differs"), { status: 400 }),
    );
    const { user } = renderDialog();

    await user.type(await screen.findByLabelText(/Onaylamak için/), "Web App");
    await user.click(screen.getByRole("button", { name: "Projeyi sil" }));

    expect(await screen.findByText(/Yazdığınız ad projenin adıyla aynı değil/)).toBeInTheDocument();
  });
});
