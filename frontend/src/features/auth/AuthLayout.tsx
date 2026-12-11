import * as React from "react";
import { ArrowLeft, GitBranch, KeyRound, ShieldCheck } from "lucide-react";
import { Link } from "react-router-dom";
import { BrandMark } from "@/components/shared/BrandMark";
import { Lozenge } from "@/components/shared/Lozenge";
import { Button } from "@/components/ui/button";
import { Card } from "@/components/ui/card";

export interface AuthLayoutProps {
  mode: "login" | "register";
  title: string;
  subtitle: string;
  children: React.ReactNode;
  footerPrompt: React.ReactNode;
}

const HIGHLIGHTS = [
  {
    Icon: ShieldCheck,
    title: "Scoped Multi-Layer Access",
    description: "Platform, organization, and repository permissions are verified per workspace.",
  },
  {
    Icon: GitBranch,
    title: "Source-Verified Documentation",
    description: "Track repository changes, inspect code evidence, and govern review approvals.",
  },
  {
    Icon: KeyRound,
    title: "Flexible Sign-in Methods",
    description: "Use email and password or link verified GitHub and Google accounts.",
  },
];

/**
 * Two-column flat authentication layout shared by Sign in and Create account pages.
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
      <header className="flex h-[52px] items-center justify-between border-b border-[var(--border-default)] bg-[var(--bg-surface)] px-5 sm:px-7">
        <Link to="/" className="no-underline">
          <BrandMark />
        </Link>
        <Link to="/" className="no-underline">
          <Button size="sm">
            <ArrowLeft className="h-3.5 w-3.5" aria-hidden="true" />
            Back to home
          </Button>
        </Link>
      </header>

      <main className="mx-auto grid w-full max-w-[1040px] flex-1 grid-cols-1 items-center gap-8 px-5 py-8 lg:grid-cols-[minmax(0,1.05fr)_minmax(0,430px)]">
        <section className="hidden space-y-4 lg:block">
          <Lozenge tone="accent">Verified Identity</Lozenge>
          <h2 className="text-2xl font-bold tracking-tight text-[var(--text-primary)]">
            {mode === "login"
              ? "Sign in to your LivingDocs workspace"
              : "Create your LivingDocs identity"}
          </h2>
          <p className="max-w-md text-sm text-[var(--text-secondary)]">
            Authenticate once to govern documentation drift, inspect repository evidence, and manage workspace reviews.
          </p>
          <ul className="space-y-2.5 pt-1">
            {HIGHLIGHTS.map(({ Icon, title: itemTitle, description }) => (
              <li
                key={itemTitle}
                className="flex items-start gap-3 rounded-[6px] border border-[var(--border-default)] bg-[var(--bg-surface)] p-3"
              >
                <span className="grid h-7 w-7 shrink-0 place-items-center rounded-[4px] bg-[var(--accent-tint)] text-[var(--accent-hover)]">
                  <Icon className="h-4 w-4" aria-hidden="true" />
                </span>
                <div>
                  <strong className="block text-[13px] font-semibold text-[var(--text-primary)]">
                    {itemTitle}
                  </strong>
                  <p className="mt-0.5 text-xs text-[var(--text-secondary)]">{description}</p>
                </div>
              </li>
            ))}
          </ul>
        </section>

        <Card className="mx-auto w-full max-w-[430px] px-6 py-6">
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
