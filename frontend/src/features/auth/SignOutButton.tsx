import { useState } from "react";
import { describeError } from "@/api/client/problem";
import { useAuth } from "@/auth/AuthProvider";
import { Button } from "@/components/ui/button";

export function SignOutButton() {
  const { signOut, isSigningOut } = useAuth();
  const [error, setError] = useState<string | null>(null);

  async function handleSignOut() {
    setError(null);
    try {
      await signOut();
    } catch (problem) {
      setError(describeError(problem));
    }
  }

  return (
    <>
      {error ? <span role="alert" className="text-xs text-[var(--danger-text)]">{error}</span> : null}
      <Button size="sm" onClick={() => void handleSignOut()} disabled={isSigningOut}>
        {isSigningOut ? "Signing out..." : "Sign out"}
      </Button>
    </>
  );
}
