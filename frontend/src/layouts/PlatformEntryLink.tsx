import { Link } from "react-router-dom";
import { useAuth } from "@/auth/AuthProvider";
import { resolvePlatformHome } from "@/auth/platformAccess";

export function PlatformEntryLink() {
  const { accessContext } = useAuth();
  const href = resolvePlatformHome(accessContext);
  return href ? <Link to={href}>Platform Admin</Link> : null;
}
