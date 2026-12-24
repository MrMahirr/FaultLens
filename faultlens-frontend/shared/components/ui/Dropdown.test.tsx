import userEvent from "@testing-library/user-event";
import { describe, expect, it, vi } from "vitest";
import { render, screen } from "@/test/rtl";
import { Dropdown, type DropdownItem } from "./Dropdown";

function setup(items: DropdownItem[], onSelect = vi.fn()) {
  render(
    <>
      <Dropdown
        label="Actions"
        items={items}
        onSelect={onSelect}
        trigger={<button type="button">Open</button>}
      />
      <button type="button">After</button>
    </>,
  );
  return { onSelect, user: userEvent.setup() };
}

const ITEMS: DropdownItem[] = [
  { value: "a", label: "Alpha" },
  { value: "b", label: "Beta" },
  { value: "c", label: "Gamma" },
];

describe("Dropdown", () => {
  it("opens on click, focuses the first item and moves with the arrow keys", async () => {
    const { user } = setup(ITEMS);
    await user.click(screen.getByRole("button", { name: "Open" }));

    expect(screen.getByRole("menuitem", { name: "Alpha" })).toHaveFocus();
    await user.keyboard("{ArrowDown}");
    expect(screen.getByRole("menuitem", { name: "Beta" })).toHaveFocus();
    await user.keyboard("{End}");
    expect(screen.getByRole("menuitem", { name: "Gamma" })).toHaveFocus();
    await user.keyboard("{ArrowDown}");
    expect(screen.getByRole("menuitem", { name: "Alpha" })).toHaveFocus();
  });

  it("selects an item, closes and returns focus to the trigger", async () => {
    const { user, onSelect } = setup(ITEMS);
    await user.click(screen.getByRole("button", { name: "Open" }));
    await user.click(screen.getByRole("menuitem", { name: "Beta" }));

    expect(onSelect).toHaveBeenCalledWith("b");
    expect(screen.queryByRole("menu")).not.toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Open" })).toHaveFocus();
  });

  it("closes on Escape and returns focus to the trigger", async () => {
    const { user } = setup(ITEMS);
    await user.click(screen.getByRole("button", { name: "Open" }));
    await user.keyboard("{Escape}");

    expect(screen.queryByRole("menu")).not.toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Open" })).toHaveFocus();
  });

  it("closes on Tab without trapping focus", async () => {
    const { user } = setup(ITEMS);
    await user.click(screen.getByRole("button", { name: "Open" }));
    await user.keyboard("{Tab}");
    expect(screen.queryByRole("menu")).not.toBeInTheDocument();
  });

  it("keeps a disabled item reachable by keyboard (so its reason can be read) but not selectable", async () => {
    const { user, onSelect } = setup([
      { value: "leave", label: "Leave", hint: "Hand over first", disabled: true },
    ]);
    await user.click(screen.getByRole("button", { name: "Open" }));

    const item = screen.getByRole("menuitem", { name: /Leave/ });
    expect(item).toHaveFocus();
    expect(item).toHaveAttribute("aria-disabled", "true");
    expect(item).toHaveTextContent("Hand over first");

    await user.keyboard("{Enter}");
    expect(onSelect).not.toHaveBeenCalled();
    expect(screen.getByRole("menu")).toBeInTheDocument();
  });

  it("closes with Escape from a menu whose only item is disabled", async () => {
    const { user } = setup([{ value: "leave", label: "Leave", disabled: true }]);
    await user.click(screen.getByRole("button", { name: "Open" }));
    await user.keyboard("{Escape}");

    expect(screen.queryByRole("menu")).not.toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Open" })).toHaveFocus();
  });

  it("opens with ArrowDown from the trigger", async () => {
    const { user } = setup(ITEMS);
    screen.getByRole("button", { name: "Open" }).focus();
    await user.keyboard("{ArrowDown}");
    expect(screen.getByRole("menu")).toBeInTheDocument();
  });
});
