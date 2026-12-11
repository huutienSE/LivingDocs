import { render, screen } from "@testing-library/react";
import { MemoryRouter } from "react-router-dom";
import { AppProviders } from "@/app/App";
import { AppRoutes } from "@/app/router";
import { cn } from "@/lib/utils";

describe("Frontend foundation smoke checks", () => {
  it("renders the public LivingDocs landing page at root", () => {
    render(
      <AppProviders>
        <MemoryRouter initialEntries={["/"]}>
          <AppRoutes />
        </MemoryRouter>
      </AppProviders>,
    );
    expect(
      screen.getByRole("heading", { name: "Keep engineering docs in sync with live code." }),
    ).toBeInTheDocument();
  });

  it("merges Tailwind classes with cn()", () => {
    expect(cn("px-2 py-1", "px-4")).toBe("py-1 px-4");
  });
});
