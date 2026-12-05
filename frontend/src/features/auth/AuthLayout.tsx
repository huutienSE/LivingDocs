import * as React from "react";
import { ArrowLeft } from "lucide-react";
import { Link } from "react-router-dom";
import { BrandMark } from "@/components/shared/BrandMark";
import { Button } from "@/components/ui/button";
import { Card } from "@/components/ui/card";

export interface AuthLayoutProps {
  mode: "login" | "register";
  title: string;
  subtitle: string;
  children: React.ReactNode;
  footerPrompt: React.ReactNode;
}

/**
 * Centered authentication layout shared by Sign in and Create account pages.
 */
export function AuthLayout({
  mode,
  title,
  subtitle,
  children,
  footerPrompt,
}: AuthLayoutProps) {
  return (
    <div className="flex min-h-screen flex-col bg-[var(--bg-canvas)]">
      <header className="flex h-[52px] items-center justify-between border-b border-[var(--border-default)] bg-[var(--bg-surface)] px-7">
        <Link to="/" className="no-underline">
          <BrandMark />
        </Link>
        <Link to="/">
          <Button size="sm">
            <ArrowLeft className="h-3.5 w-3.5" aria-hidden="true" />
            Back to home
          </Button>
        </Link>
      </header>

      <main className="flex flex-1 items-center justify-center px-5 py-8">
        <Card className="w-full max-w-[410px] px-6 py-6">
          <div className="mb-4">
            <h1 className="text-xl font-semibold text-[var(--text-primary)]">{title}</h1>
            <p className="mt-1 text-[13px] text-[var(--text-secondary)]">{subtitle}</p>
          </div>

          <div
            role="tablist"
            aria-label="Authentication mode"
            className="mb-4 grid grid-cols-2 gap-1 rounded-[4px] border border-[var(--border-default)] bg-[var(--bg-subtle)] p-[3px]"
          >
            <Link
              to="/login"
              role="tab"
              aria-selected={mode === "login"}
              className={
                mode === "login"
                  ? "flex h-[30px] items-center justify-center rounded-[3px] border border-[var(--border-default)] bg-[var(--bg-surface)] text-[13px] font-semibold text-[var(--text-primary)] no-underline"
                  : "flex h-[30px] items-center justify-center rounded-[3px] text-[13px] font-medium text-[var(--text-secondary)] no-underline hover:text-[var(--text-primary)]"
              }
            >
              Sign in
            </Link>
            <Link
              to="/register"
              role="tab"
              aria-selected={mode === "register"}
              className={
                mode === "register"
                  ? "flex h-[30px] items-center justify-center rounded-[3px] border border-[var(--border-default)] bg-[var(--bg-surface)] text-[13px] font-semibold text-[var(--text-primary)] no-underline"
                  : "flex h-[30px] items-center justify-center rounded-[3px] text-[13px] font-medium text-[var(--text-secondary)] no-underline hover:text-[var(--text-primary)]"
              }
            >
              Create account
            </Link>
          </div>

          {children}

          <div className="mt-4 border-t border-[var(--border-hairline)] pt-3.5 text-center text-[13px] text-[var(--text-secondary)]">
            {footerPrompt}
          </div>
        </Card>
      </main>
    </div>
  );
}
