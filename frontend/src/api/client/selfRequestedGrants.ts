const selfRequestedGrantIds = new Set<string>();
const listeners = new Set<() => void>();

function notifyListeners(): void {
  for (const listener of listeners) {
    listener();
  }
}

/**
 * Records a grant ID requested by the active identity in memory to pre-disable self-verification.
 */
export function markGrantSelfRequested(grantId: string): void {
  if (!selfRequestedGrantIds.has(grantId)) {
    selfRequestedGrantIds.add(grantId);
    notifyListeners();
  }
}

/**
 * Checks whether a grant was created or flagged as self-requested in the active session.
 */
export function isGrantSelfRequested(grantId: string): boolean {
  return selfRequestedGrantIds.has(grantId);
}

/**
 * Clears session-scoped self-requested grant IDs on sign out or 401 expiry.
 */
export function clearSelfRequestedGrants(): void {
  if (selfRequestedGrantIds.size > 0) {
    selfRequestedGrantIds.clear();
    notifyListeners();
  }
}

/**
 * Subscribes components to changes in the in-memory self-requested grant set.
 */
export function subscribeSelfRequestedGrants(listener: () => void): () => void {
  listeners.add(listener);
  return () => {
    listeners.delete(listener);
  };
}
