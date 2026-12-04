import { render, screen } from "@testing-library/react";
import { App } from "@/app/App";
import { cn } from "@/lib/utils";

describe("Frontend scaffold smoke checks", () => {
  it("renders the LivingDocs scaffold heading", () => {
    render(<App />);
    expect(screen.getByRole("heading", { name: "LivingDocs" })).toBeInTheDocument();
  });

  it("merges Tailwind classes with cn()", () => {
    expect(cn("px-2 py-1", "px-4")).toBe("py-1 px-4");
  });
});
