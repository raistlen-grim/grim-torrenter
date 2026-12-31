import { ChangeDetectionStrategy, Component, DestroyRef, computed, inject, signal, viewChild } from '@angular/core';
import { FormControl, FormRecord, ReactiveFormsModule } from '@angular/forms';
import { HlmAlertDialog, HlmAlertDialogImports } from '@spartan-ng/helm/alert-dialog';
import { HlmButton } from '@spartan-ng/helm/button';
import { HlmInput } from '@spartan-ng/helm/input';
import { toast } from '@spartan-ng/brain/sonner';
import { Observable, Subject } from 'rxjs';

import { Settings, ThemePreference } from '../models/settings.model';
import { SettingsService } from '../services/settings.service';
import { ThemeService } from '../services/theme.service';
import { HasUnsavedChanges } from '../services/unsaved-changes.guard';
import { apiErrorMessage } from '../shared/api-error';
import { BlocklistExtras } from './blocklist-extras';
import { LabelsExtras } from './labels-extras';
import { ProxyExtras } from './proxy-extras';
import { SecurityExtras } from './security-extras';
import {
  Field,
  FormValue,
  GROUPS,
  GroupId,
  fieldError,
  isShown,
  switchControl,
  toFormValues,
  toSettings,
} from './settings-fields';

/**
 * Settings, one group at a time (design_docs/0108). The fields are generated from the
 * declarations in settings-fields.ts; this component draws them, holds the form, and saves.
 *
 * <p>One Save for everything: the form's values are laid over the last settings the server
 * sent and the whole object is PUT, so nothing this page doesn't know about is lost. The
 * server validates and its message is shown as-is if it refuses. Three rules are checked here
 * first because the fix is on this page: a blocklist needs a source, a proxy needs a host and
 * port, and requiring a password needs one to exist.
 *
 * <p>The theme is previewed as it is chosen and put back if the page is left without saving.
 * Leaving with unsaved changes asks first (unsavedChangesGuard), as does closing the tab.
 */
@Component({
  selector: 'app-settings-page',
  imports: [
    BlocklistExtras,
    HlmAlertDialogImports,
    HlmButton,
    HlmInput,
    LabelsExtras,
    ProxyExtras,
    ReactiveFormsModule,
    SecurityExtras,
  ],
  templateUrl: './settings-page.html',
  changeDetection: ChangeDetectionStrategy.OnPush,
  host: { '(window:beforeunload)': 'onBeforeUnload($event)' },
})
export class SettingsPage implements HasUnsavedChanges {
  private readonly settingsService = inject(SettingsService);
  private readonly themeService = inject(ThemeService);
  private readonly leaveDialog = viewChild<HlmAlertDialog>('leaveDialog');

  readonly groups = GROUPS;
  readonly activeId = signal<GroupId>('speed');
  readonly active = computed(() => GROUPS.find((group) => group.id === this.activeId()) ?? GROUPS[0]);

  readonly form = signal<FormRecord<FormControl<FormValue>> | null>(null);
  readonly loadFailed = signal(false);
  readonly saving = signal(false);
  /** Set by a failed save attempt, so errors appear only once the user has tried to save. */
  readonly showErrors = signal(false);
  private readonly passwordSet = signal(false);
  private baseline: Settings | null = null;
  private leaveAnswer: Subject<boolean> | null = null;

  constructor() {
    this.load();
    inject(DestroyRef).onDestroy(() => {
      // Undo an unsaved theme preview.
      if (this.baseline) {
        this.themeService.preview(this.baseline.theme);
      }
    });
  }

  load(): void {
    this.loadFailed.set(false);
    this.settingsService.current().subscribe({
      next: (settings) => this.reset(settings),
      error: () => this.loadFailed.set(true),
    });
  }

  private reset(settings: Settings): void {
    this.baseline = settings;
    const controls: Record<string, FormControl<FormValue>> = {};
    for (const [key, value] of Object.entries(toFormValues(settings))) {
      controls[key] = new FormControl<FormValue>(value);
    }
    this.form.set(new FormRecord(controls));
    this.showErrors.set(false);
    this.themeService.preview(settings.theme);
  }

  /** Template helpers. Called from the template; each reads the form, which changes only on
   * events inside this component, so OnPush re-renders when they would change. */
  values(): Record<string, FormValue> {
    return this.form()?.getRawValue() ?? {};
  }

  shown(field: Field): boolean {
    return isShown(field, this.values());
  }

  on(field: Field): boolean {
    return field.kind === 'optionalNumber' && this.values()[this.switchName(field)] === true;
  }

  switchName(field: Field): string {
    return field.kind === 'optionalNumber' ? (field.enabledKey ?? switchControl(field.key)) : field.key;
  }

  error(field: Field): string | null {
    return this.showErrors() ? fieldError(field, this.values()) : null;
  }

  onThemeChange(field: Field): void {
    if (field.key === 'theme') {
      this.themeService.preview(this.values()['theme'] as ThemePreference);
    }
  }

  onPasswordSet(set: boolean): void {
    this.passwordSet.set(set);
  }

  discard(): void {
    if (this.baseline) {
      this.reset(this.baseline);
    }
  }

  /** The first problem that stops a save, with the group it is in, or null. */
  private problem(values: Record<string, FormValue>): { group: GroupId; message: string } | null {
    for (const group of GROUPS) {
      for (const field of group.fields) {
        const message = fieldError(field, values);
        if (message) {
          return { group: group.id, message: `${field.label}: ${message}` };
        }
      }
    }
    if (values['blocklistEnabled'] === true && String(values['blocklistSource'] ?? '').trim() === '') {
      return { group: 'blocklist', message: 'Enter a blocklist source before switching the blocklist on.' };
    }
    const port = Number(values['proxyPort']);
    if (
      values['proxyEnabled'] === true &&
      (String(values['proxyHost'] ?? '').trim() === '' || !(port >= 1 && port <= 65535))
    ) {
      return { group: 'proxy', message: 'Enter a proxy host and a port from 1 to 65535 before switching the proxy on.' };
    }
    if (values['authEnabled'] === true && !this.passwordSet() && this.baseline?.authEnabled !== true) {
      return { group: 'security', message: 'Set a password before requiring one.' };
    }
    return null;
  }

  save(): void {
    const form = this.form();
    if (!form || !this.baseline || this.saving()) {
      return;
    }
    const values = form.getRawValue();
    const problem = this.problem(values);
    if (problem) {
      this.showErrors.set(true);
      this.activeId.set(problem.group);
      toast.error('Not saved', { description: problem.message });
      return;
    }
    this.saving.set(true);
    this.settingsService.update(toSettings(this.baseline, values)).subscribe({
      next: (saved) => {
        this.saving.set(false);
        this.reset(saved);
        toast.success('Settings saved');
      },
      error: (error: unknown) => {
        this.saving.set(false);
        toast.error('Could not save the settings', {
          description: apiErrorMessage(error, 'Please try again.'),
          duration: 10_000,
        });
      },
    });
  }

  confirmLeave(): boolean | Observable<boolean> {
    const dialog = this.leaveDialog();
    if (!this.form()?.dirty || this.saving() || !dialog) {
      return true;
    }
    this.leaveAnswer = new Subject<boolean>();
    dialog.open();
    return this.leaveAnswer;
  }

  /** Called by the dialog's buttons and when it is dismissed (which counts as staying). */
  answerLeave(leave: boolean): void {
    this.leaveAnswer?.next(leave);
    this.leaveAnswer?.complete();
    this.leaveAnswer = null;
  }

  onBeforeUnload(event: BeforeUnloadEvent): void {
    if (this.form()?.dirty) {
      event.preventDefault();
    }
  }
}
