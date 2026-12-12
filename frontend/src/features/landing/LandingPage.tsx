import { ArrowRight, CheckSquare, Lock, Shield } from "lucide-react";
import { Link } from "react-router-dom";
import { BrandMark } from "@/components/shared/BrandMark";
import { Lozenge } from "@/components/shared/Lozenge";
import { Button } from "@/components/ui/button";
import { Card } from "@/components/ui/card";

const WORKFLOW_STAGES = [
  {
    step: "1",
    title: "Workspace & Access Setup",
    description: "Invite team members and verify repository access.",
    badge: "Admin",
    tone: "success" as const,
  },
  {
    step: "2",
    title: "Draft & Edit",
    description: "Author Markdown docs linked to your repository.",
    badge: "Author",
    tone: "neutral" as const,
  },
  {
    step: "3",
    title: "Staff Review",
    description: "Add inline feedback and approve or return drafts.",
    badge: "Review",
    tone: "pending" as const,
  },
  {
    step: "4",
    title: "Final Approval & Publish",
    description: "Confirm code state before publishing to teams.",
    badge: "Publish",
    tone: "accent" as const,
  },
];

const ACCOUNTABILITY_PILLARS = [
  {
    title: "Workspace Isolation",
    description:
      "Separate organization administration from developer, reviewer, and manager roles per workspace.",
    Icon: Shield,
  },
  {
    title: "Verified Repository Access",
    description:
      "Dual-control approval ensures repository permissions are reviewed before workflows go active.",
    Icon: CheckSquare,
  },
  {
    title: "Protected Publishing",
    description:
      "Version checks prevent stale edits or outdated drafts from being published without review.",
    Icon: Lock,
  },
];

/**
 * Public entry page introducing LivingDocs before users sign in or register.
 */
export function LandingPage() {
  return (
    <div className="flex min-h-screen flex-col bg-[var(--bg-canvas)] text-[var(--text-primary)]">
      <header className="h-14 border-b border-[var(--border-default)] bg-[var(--bg-surface)] px-6 lg:px-9">
        <div className="mx-auto flex h-full max-w-[1140px] items-center justify-between">
          <div className="flex items-center">
            <Link to="/" className="no-underline">
              <BrandMark />
            </Link>
            <nav
              aria-label="Primary sections"
              className="ml-8 hidden items-center gap-6 text-[13px] text-[var(--text-secondary)] sm:flex"
            >
              <a href="#workflow" className="hover:text-[var(--text-primary)]">
                Workflow
              </a>
              <a href="#accountability" className="hover:text-[var(--text-primary)]">
                Access Control
              </a>
              <a href="#workflow" className="hover:text-[var(--text-primary)]">
                Reviews
              </a>
            </nav>
          </div>
          <div className="flex items-center gap-2">
            <Link to="/login">
              <Button>Sign in</Button>
            </Link>
            <Link to="/register">
              <Button variant="primary">Create account</Button>
            </Link>
          </div>
        </div>
      </header>

      <section id="workflow" className="border-b border-[var(--border-default)] bg-[var(--bg-surface)] px-6 py-14 lg:px-9">
        <div className="mx-auto grid max-w-[1140px] grid-cols-1 items-center gap-10 lg:grid-cols-[1.15fr_0.85fr] lg:gap-12">
          <div>
            <Lozenge tone="accent">Documentation Governance</Lozenge>
            <h1 className="mt-3.5 text-[32px] font-bold leading-[1.16] tracking-[-0.02em] text-[var(--text-primary)] sm:text-[36px]">
              Keep engineering docs in sync with live code.
            </h1>
            <p className="mt-3 max-w-[520px] text-base leading-relaxed text-[var(--text-secondary)]">
              Connect repositories, organize teams by workspace, and review every update before it goes live.
            </p>
            <div className="mt-6 flex flex-wrap items-center gap-2.5">
              <Link to="/login">
                <Button variant="primary" size="lg">
                  Sign in
                  <ArrowRight className="h-4 w-4" aria-hidden="true" />
                </Button>
              </Link>
              <Link to="/register">
                <Button size="lg">Create account</Button>
              </Link>
            </div>
          </div>

          <Card className="overflow-hidden">
            <div className="flex items-center justify-between border-b border-[var(--border-default)] bg-[var(--bg-canvas)] px-4 py-2.5 text-xs font-semibold text-[var(--text-secondary)]">
              <span>Publishing Workflow</span>
              <Lozenge>4 Stages</Lozenge>
            </div>
            <div>
              {WORKFLOW_STAGES.map((item) => (
                <div
                  key={item.step}
                  className="flex items-start justify-between gap-3 border-b border-[var(--border-hairline)] px-4 py-3 last:border-b-0"
                >
                  <div className="flex gap-2.5">
                    <span className="font-mono-meta mt-0.5 inline-flex h-[22px] w-[22px] shrink-0 items-center justify-center rounded-[4px] border border-[var(--border-default)] bg-[var(--bg-canvas)] text-[11px] font-semibold">
                      {item.step}
                    </span>
                    <div>
                      <div className="text-[13px] font-semibold text-[var(--text-primary)]">
                        {item.title}
                      </div>
                      <div className="text-xs text-[var(--text-secondary)]">
                        {item.description}
                      </div>
                    </div>
                  </div>
                  <Lozenge tone={item.tone}>{item.badge}</Lozenge>
                </div>
              ))}
            </div>
          </Card>
        </div>
      </section>

      <section id="accountability" className="flex-1 bg-[var(--bg-canvas)] px-6 py-10 lg:px-9">
        <div className="mx-auto max-w-[1140px]">
          <h2 className="text-base font-semibold text-[var(--text-primary)]">
            Built for engineering accountability
          </h2>
          <div className="mt-4 grid grid-cols-1 gap-4 md:grid-cols-3">
            {ACCOUNTABILITY_PILLARS.map(({ title, description, Icon }) => (
              <Card key={title} className="p-5">
                <div className="mb-3 inline-flex h-[30px] w-[30px] items-center justify-center rounded-[4px] border border-[var(--border-default)] bg-[var(--bg-canvas)] text-[var(--accent-primary)]">
                  <Icon className="h-4 w-4" aria-hidden="true" />
                </div>
                <h3 className="text-sm font-semibold text-[var(--text-primary)]">{title}</h3>
                <p className="mt-1.5 text-[13px] leading-relaxed text-[var(--text-secondary)]">
                  {description}
                </p>
              </Card>
            ))}
          </div>
        </div>
      </section>

      <footer className="border-t border-[var(--border-default)] bg-[var(--bg-surface)] px-6 py-3.5 text-xs text-[var(--text-muted)] lg:px-9">
        <div className="mx-auto flex max-w-[1140px] items-center justify-between">
          <span>LivingDocs</span>
          <span>Engineering documentation governance</span>
        </div>
      </footer>
    </div>
  );
}
