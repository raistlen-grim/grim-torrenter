import { Settings } from '../models/settings.model';
import { GROUPS, fieldError, switchControl, toFormValues, toSettings } from './settings-fields';

const settings = {
  theme: 'SYSTEM',
  uploadRateLimitBytesPerSec: 0,
  downloadRateLimitBytesPerSec: 2048 * 1024,
  rateLimitBurstSeconds: 0,
  rateLimitScheduleEnabled: false,
  rateLimitScheduleStart: '23:00',
  rateLimitScheduleEnd: '07:00',
  scheduledUploadRateLimitBytesPerSec: 0,
  scheduledDownloadRateLimitBytesPerSec: 0,
  seedRatioLimitEnabled: false,
  seedRatioLimit: 2,
  seedTimeLimitEnabled: true,
  seedTimeLimitMinutes: 90,
  eventLogRetentionDays: 30,
  proxyPort: 1080,
} as Settings;

function field(key: string) {
  const found = GROUPS.flatMap((group) => group.fields).find((f) => f.key === key);
  if (!found) {
    throw new Error(`no field ${key}`);
  }
  return found;
}

describe('settings fields', () => {
  it('declares each setting at most once', () => {
    const keys = GROUPS.flatMap((group) => group.fields.map((f) => f.key));
    expect(new Set(keys).size).toBe(keys.length);
  });

  it('shows a byte rate as KB/s and minutes as hours', () => {
    const values = toFormValues(settings);
    expect(values['downloadRateLimitBytesPerSec']).toBe(2048);
    expect(values['seedTimeLimitMinutes']).toBe(1.5);
  });

  it('reads a zero limit as switched off, starting from the fallback', () => {
    const values = toFormValues(settings);
    expect(values[switchControl('uploadRateLimitBytesPerSec')]).toBe(false);
    expect(values['uploadRateLimitBytesPerSec']).toBe(1024);
    expect(values[switchControl('downloadRateLimitBytesPerSec')]).toBe(true);
  });

  it('round-trips unchanged values', () => {
    // toMatchObject: this fixture holds only some settings; the real object holds them all.
    expect(toSettings(settings, toFormValues(settings))).toMatchObject(settings);
  });

  it('sends 0 for a limit switched off and the scaled value for one switched on', () => {
    const values = toFormValues(settings);
    values[switchControl('downloadRateLimitBytesPerSec')] = false;
    values[switchControl('uploadRateLimitBytesPerSec')] = true;
    values['uploadRateLimitBytesPerSec'] = 500;
    const saved = toSettings(settings, values);
    expect(saved.downloadRateLimitBytesPerSec).toBe(0);
    expect(saved.uploadRateLimitBytesPerSec).toBe(500 * 1024);
  });

  it('keeps the stored number when a limit with its own switch is turned off', () => {
    const values = toFormValues(settings);
    values['seedTimeLimitEnabled'] = false;
    values['seedTimeLimitMinutes'] = 5;
    const saved = toSettings(settings, values);
    expect(saved.seedTimeLimitEnabled).toBe(false);
    expect(saved.seedTimeLimitMinutes).toBe(90);
  });

  it('sends back settings the page does not declare', () => {
    const withExtra = { ...settings, somethingNew: 7 } as unknown as Settings;
    expect(toSettings(withExtra, toFormValues(withExtra))).toMatchObject({ somethingNew: 7 });
  });

  it('checks a number only while it is shown and switched on', () => {
    const values = toFormValues(settings);
    values['eventLogRetentionDays'] = 0;
    expect(fieldError(field('eventLogRetentionDays'), values)).toBe('Enter 1 or more.');

    values['uploadRateLimitBytesPerSec'] = 0;
    expect(fieldError(field('uploadRateLimitBytesPerSec'), values)).toBeNull();
    values[switchControl('uploadRateLimitBytesPerSec')] = true;
    expect(fieldError(field('uploadRateLimitBytesPerSec'), values)).toBe('Enter 1 or more.');

    values['scheduledUploadRateLimitBytesPerSec'] = null;
    values[switchControl('scheduledUploadRateLimitBytesPerSec')] = true;
    expect(fieldError(field('scheduledUploadRateLimitBytesPerSec'), values)).toBeNull();
    values['rateLimitScheduleEnabled'] = true;
    expect(fieldError(field('scheduledUploadRateLimitBytesPerSec'), values)).toBe('Enter 1 or more.');
  });
});
