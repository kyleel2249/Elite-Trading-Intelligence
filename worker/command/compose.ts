import { commandPageFull } from "./views.ts";

/** The command centre no longer embeds execution journal or performance-report views; those are PDF downloads. */
export function commandPageComplete(): string {
  return commandPageFull();
}
