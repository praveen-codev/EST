import { Badge } from "@/components/ui/badge";
import type { Features } from "@/lib/domain/state";

const TRACK_LABELS = { prod: "Production", sandbox: "Sandbox", "calendar-sandbox": "Calendar Sandbox" };

export function TrackBadge({ track }: { track: Features["track"] }) {
  return (
    <Badge
      variant="outline"
      className={track === "prod" ? "border-success/40 text-success" : "border-warning/40 text-warning"}
    >
      {TRACK_LABELS[track]}
    </Badge>
  );
}
