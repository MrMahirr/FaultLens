import { render, screen } from "@/test/rtl";
import userEvent from "@testing-library/user-event";
import { describe, expect, it, vi } from "vitest";
import { Pagination } from "./Pagination";

describe("Pagination", () => {
  describe("exact-total mode", () => {
    it("hides when there is only one page", () => {
      const { container } = render(
        <Pagination currentPage={1} totalPages={1} onPageChange={vi.fn()} />,
      );
      expect(container).toBeEmptyDOMElement();
    });

    it("renders numbered pages and jumps directly to another page", async () => {
      const onPageChange = vi.fn();
      render(<Pagination currentPage={2} totalPages={8} onPageChange={onPageChange} />);

      expect(screen.getByRole("button", { name: "Sayfa 2" })).toHaveAttribute(
        "aria-current",
        "page",
      );
      await userEvent.click(screen.getByRole("button", { name: "Sayfa 8" }));
      expect(onPageChange).toHaveBeenCalledWith(8);

      await userEvent.click(screen.getByRole("button", { name: "Önceki sayfa" }));
      expect(onPageChange).toHaveBeenCalledWith(1);

      await userEvent.click(screen.getByRole("button", { name: "Sonraki sayfa" }));
      expect(onPageChange).toHaveBeenCalledWith(3);
    });
  });

  describe("hasNext-only mode (uncounted slice)", () => {
    it("hides on page 1 when there is no next page", () => {
      const { container } = render(
        <Pagination currentPage={1} hasNext={false} onPageChange={vi.fn()} />,
      );
      expect(container).toBeEmptyDOMElement();
    });

    it("renders only previous, current page label, and next without a last-page jump", async () => {
      const onPageChange = vi.fn();
      render(<Pagination currentPage={1} hasNext={true} onPageChange={onPageChange} />);

      const prev = screen.getByRole("button", { name: "Önceki sayfa" });
      const next = screen.getByRole("button", { name: "Sonraki sayfa" });
      expect(prev).toBeDisabled();
      expect(next).toBeEnabled();

      // Only the two nav buttons exist — no numbered or last-page jump buttons.
      expect(screen.getAllByRole("button")).toHaveLength(2);
      expect(screen.getByText("Sayfa 1")).toHaveAttribute("aria-current", "page");

      await userEvent.click(next);
      expect(onPageChange).toHaveBeenCalledWith(2);
    });

    it("enables previous and disables next on the last slice page", async () => {
      const onPageChange = vi.fn();
      render(
        <Pagination
          currentPage={3}
          totalPages={null}
          hasNext={false}
          onPageChange={onPageChange}
        />,
      );

      const prev = screen.getByRole("button", { name: "Önceki sayfa" });
      const next = screen.getByRole("button", { name: "Sonraki sayfa" });
      expect(prev).toBeEnabled();
      expect(next).toBeDisabled();
      expect(screen.getByText("Sayfa 3")).toHaveAttribute("aria-current", "page");

      await userEvent.click(prev);
      expect(onPageChange).toHaveBeenCalledWith(2);
    });

    it("supports keyboard activation on prev and next controls", async () => {
      const onPageChange = vi.fn();
      render(<Pagination currentPage={2} hasNext={true} onPageChange={onPageChange} />);

      await userEvent.tab();
      expect(screen.getByRole("button", { name: "Önceki sayfa" })).toHaveFocus();
      await userEvent.keyboard("{Enter}");
      expect(onPageChange).toHaveBeenCalledWith(1);

      await userEvent.tab();
      expect(screen.getByRole("button", { name: "Sonraki sayfa" })).toHaveFocus();
      await userEvent.keyboard(" ");
      expect(onPageChange).toHaveBeenCalledWith(3);
    });
  });
});
