import { Injectable, inject, signal } from '@angular/core';

import { ThemePreference } from '../models/settings.model';
import { SettingsService } from './settings.service';

type ResolvedTheme = 'light' | 'dark';

/**
 * Applies the light/dark theme by setting a `dark` class on `<html>` - this app's tokens
 * (src/theme/tokens.css) and spartan/ui's `dark:` variant both key off that class, so there is
 * one thing to keep in sync. `SYSTEM` is resolved here, live, via `matchMedia`, into a concrete
 * light/dark value, so an explicit LIGHT/DARK choice can override the OS. See design_docs/0109.
 *
 * Started eagerly by App's constructor injecting it, rather than on first use elsewhere, since
 * the whole point is applying the right theme before the user sees anything.
 *
 * <p>Stability note: the preference itself is persisted through the same backend Settings API
 * as every other setting (a deliberate choice over browser localStorage, confirmed with the
 * user - see design_docs/0032's "Manual theme switcher" section), which means, unlike a localStorage-backed preference,
 * it can't be read synchronously before first paint. The constructor applies the OS's current
 * `prefers-color-scheme` immediately as a best-effort guess (correct outright for the common
 * SYSTEM case, and self-corrects the moment the real GET resolves for an explicit LIGHT/DARK
 * override) rather than leaving the page unstyled or guessing light unconditionally.
 */
@Injectable({ providedIn: 'root' })
export class ThemeService {
  private readonly settingsService = inject(SettingsService);
  private readonly media = matchMedia('(prefers-color-scheme: dark)');

  /** Mirrors whichever of the three the user has picked - the confirmed backend value once
   * the initial GET resolves, and live-previewed values from the settings page's own selector
   * before Save (see preview()). */
  readonly preference = signal<ThemePreference>('SYSTEM');

  /** The theme actually on screen. For the few things that can't follow the `dark` class on
   * their own and need telling (the toaster). */
  private readonly _resolved = signal<ResolvedTheme>('light');
  readonly resolved = this._resolved.asReadonly();

  constructor() {
    this.applyResolved(this.resolve('SYSTEM'));

    // Only matters while the preference is actually SYSTEM - an explicit LIGHT/DARK override
    // should keep ignoring OS changes, same as it ignores the OS right now.
    this.media.addEventListener('change', () => {
      if (this.preference() === 'SYSTEM') {
        this.applyResolved(this.resolve('SYSTEM'));
      }
    });

    this.settingsService.current().subscribe((settings) => this.preview(settings.theme));
  }

  /** Applies a preference immediately (both the settings page's own selector, for instant
   * visual feedback before its own Save button is clicked, and this service's own startup
   * once the real backend value loads - see the constructor). Deliberately does not persist
   * anything itself; SettingsPage's own save() is still the one place that PUTs to the
   * backend, exactly like every other settings group - this only ever affects what's on
   * screen. */
  preview(preference: ThemePreference): void {
    this.preference.set(preference);
    this.applyResolved(this.resolve(preference));
  }

  private resolve(preference: ThemePreference): ResolvedTheme {
    if (preference === 'SYSTEM') {
      return this.media.matches ? 'dark' : 'light';
    }
    return preference === 'DARK' ? 'dark' : 'light';
  }

  private applyResolved(resolved: ResolvedTheme): void {
    document.documentElement.classList.toggle('dark', resolved === 'dark');
    this._resolved.set(resolved);
  }
}
