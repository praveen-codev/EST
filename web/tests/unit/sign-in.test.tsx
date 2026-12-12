import { cleanup, render, screen } from "@testing-library/react";
import { afterEach, expect, it, vi } from "vitest";
import { SignIn } from "@/components/auth/sign-in";

vi.mock("next/navigation", () => ({
  useRouter: () => ({ replace: vi.fn() }),
  useSearchParams: () => new URLSearchParams(),
}));
vi.mock("@/lib/api/auth", () => ({
  useAuth: (select: (state: { status: string }) => unknown) => select({ status: "signed-out" }),
}));

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

it.each([
  ["prod", "Production", "text-success"],
  ["sandbox", "Sandbox", "text-warning"],
  ["calendar-sandbox", "Calendar Sandbox", "text-warning"],
])("shows the correct signed-out badge for %s", async (track, label, color) => {
  vi.stubGlobal("fetch", vi.fn().mockResolvedValue({
    json: async () => ({ track, calendarSyncEnabled: true, devMode: false, googleClientId: "" }),
  }));
  render(<SignIn />);

  expect((await screen.findByText(label)).classList.contains(color)).toBe(true);
  if (track !== "prod") expect(screen.queryByText("Production")).toBeNull();
});
