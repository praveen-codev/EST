import { cleanup, render, screen } from "@testing-library/react";
import { toast } from "sonner";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import { LinkedCalendars } from "@/components/settings/linked-calendars";
import { useStore } from "@/lib/domain/store";

const initialState = useStore.getState();
const router = { replace: vi.fn() };
let params: URLSearchParams;
const load = vi.fn();

vi.mock("next/navigation", () => ({
  usePathname: () => "/settings/calendars",
  useRouter: () => router,
  useSearchParams: () => params,
}));
vi.mock("sonner", () => ({ toast: { success: vi.fn(), error: vi.fn() } }));

beforeEach(() => {
  params = new URLSearchParams();
  useStore.setState({
    hydrated: true,
    features: { ...initialState.features, mockGoogle: false },
    load,
  });
});

afterEach(() => {
  cleanup();
  useStore.setState(initialState);
  vi.clearAllMocks();
});

it("lists only the requested Google OAuth scopes", () => {
  render(<LinkedCalendars />);
  const scopeNotice = screen.getByText(/^Scopes requested:/);
  expect(scopeNotice.textContent).toMatch(
    /^Scopes requested: calendar\.events\.readonly, openid, email, profile\./,
  );
});

it.each([
  ["linked=id&initialImport=0", "No new calendar events were imported."],
  ["linked=id&initialImport=1", "Imported 1 new calendar event."],
  ["linked=id&initialImport=2", "Imported 2 new calendar events."],
  ["linked=id", "The initial sync did not complete. You can sync again from Settings."],
])("reports the import outcome and clears callback params (%s)", (query, description) => {
  params = new URLSearchParams(`${query}&keep=yes`);
  const { rerender } = render(<LinkedCalendars />);
  expect(toast.success).toHaveBeenCalledWith("Calendar linked", { id: "linked-id", description });
  expect(load).toHaveBeenCalledOnce();
  expect(router.replace).toHaveBeenCalledWith("/settings/calendars?keep=yes", { scroll: false });

  params = new URLSearchParams("keep=yes");
  rerender(<LinkedCalendars />);
  expect(toast.success).toHaveBeenCalledOnce();
});

it("shows a link error and clears it from the URL", () => {
  params = new URLSearchParams("error=Access+denied");
  render(<LinkedCalendars />);
  expect(toast.error).toHaveBeenCalledWith("Linking failed", { id: "link-error", description: "Access denied" });
  expect(toast.success).not.toHaveBeenCalled();
  expect(router.replace).toHaveBeenCalledWith("/settings/calendars", { scroll: false });
});
