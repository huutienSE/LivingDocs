import { render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { MemoryRouter } from "react-router-dom";
import { afterEach, describe, expect, it, vi } from "vitest";
import * as authApi from "@/api/authApi";
import { ApiProblemError } from "@/api/client/problem";
import { AppProviders } from "@/app/App";
import { AppRoutes } from "@/app/router";
import { clearSession } from "@/auth/session";

function renderRoute(initialEntry: string) {
  return render(
    <AppProviders>
      <MemoryRouter initialEntries={[initialEntry]}>
        <AppRoutes />
      </MemoryRouter>
    </AppProviders>,
  );
}

describe("Public Landing, Register and Login flows", () => {
  afterEach(() => {
    clearSession();
    vi.restoreAllMocks();
  });

  it("validates 12-char minimum and 72 UTF-8 byte ceiling on RegisterPage", async () => {
    const user = userEvent.setup();
    const registerSpy = vi.spyOn(authApi, "registerIdentity").mockResolvedValue({
      identityId: "id-new-1",
    });

    renderRoute("/register");

    await user.type(screen.getByLabelText("Email"), "dev@livingdocs.io");
    await user.type(screen.getByLabelText("Password"), "short-pass");
    await user.click(screen.getByRole("button", { name: "Create account" }));

    expect(await screen.findByText("Password must be at least 12 characters.")).toBeInTheDocument();
    expect(registerSpy).not.toHaveBeenCalled();

    // 25 emoji characters = 25 JS chars (under 64) but 100 UTF-8 bytes (over 72 bytes)
    const passwordInput = screen.getByLabelText("Password");
    await user.clear(passwordInput);
    await user.type(passwordInput, "😀".repeat(25));
    await user.click(screen.getByRole("button", { name: "Create account" }));

    expect(
      await screen.findByText("Password exceeds the maximum allowed byte length."),
    ).toBeInTheDocument();
    expect(registerSpy).not.toHaveBeenCalled();

    await user.clear(passwordInput);
    await user.type(passwordInput, "StrongPassword-1234");
    await user.click(screen.getByRole("button", { name: "Create account" }));

    await waitFor(() => {
      expect(registerSpy).toHaveBeenCalledTimes(1);
      expect(registerSpy.mock.calls[0][0]).toEqual({
        email: "dev@livingdocs.io",
        password: "StrongPassword-1234",
      });
    });

    expect(await screen.findByText(/Account created\./)).toBeInTheDocument();
  });

  it("renders expired session banner and preserves email when login fails", async () => {
    const user = userEvent.setup();
    vi.spyOn(authApi, "loginWithPassword").mockRejectedValue(
      new ApiProblemError({ status: 401, code: "INVALID_CREDENTIALS" }),
    );

    renderRoute("/login?reason=expired");

    expect(screen.getByText(/Session expired\./)).toBeInTheDocument();

    const emailInput = screen.getByLabelText("Email") as HTMLInputElement;
    await user.type(emailInput, "owner@livingdocs.io");
    await user.type(screen.getByLabelText("Password"), "wrong-password-123");
    await user.click(screen.getByRole("button", { name: "Sign in" }));

    expect(await screen.findByText("Incorrect email or password.")).toBeInTheDocument();
    expect(emailInput.value).toBe("owner@livingdocs.io");
  });
});
