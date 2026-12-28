/** One destination in the app's navigation. See design_docs/0108's Structure table. */
export interface Place {
  path: string;
  label: string;
}

/** The header's navigation on a wide screen. The Inbox is the home page and shows the count of
 * things needing the user (design_docs/0110). */
export const WIDE_PLACES: Place[] = [
  { path: '/inbox', label: 'Inbox' },
  { path: '/library', label: 'Library' },
  { path: '/engine', label: 'Engine' },
  { path: '/activity', label: 'Activity' },
  { path: '/settings', label: 'Settings' },
];

/** The bottom bar on a phone: fewer places, with the rest behind More. */
export const PHONE_PLACES: Place[] = [
  { path: '/inbox', label: 'Inbox' },
  { path: '/library', label: 'Library' },
  { path: '/engine', label: 'Engine' },
  { path: '/more', label: 'More' },
];
