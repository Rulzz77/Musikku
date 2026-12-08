// @vitest-environment happy-dom
import { describe, expect, it } from 'vitest';
import { normalizePlayerSettings } from './player';

describe('normalizePlayerSettings', () => {
  it('fills settings introduced by a later app version', () => {
    expect(normalizePlayerSettings({ shuffle: true, volume: 0.5 })).toMatchObject({
      shuffle: true,
      volume: 0.5,
      repeat: 'off',
      autoplay: true,
      automixBars: 16,
    });
  });

  it('rejects invalid enum and option values from persisted settings', () => {
    expect(normalizePlayerSettings({
      repeat: 'forever',
      crossfadeSec: 7,
      automixBars: 999,
    })).toMatchObject({
      repeat: 'off',
      crossfadeSec: 0,
      automixBars: 16,
    });
  });

  it('clamps finite volume to the audio element range and replaces invalid numbers', () => {
    expect(normalizePlayerSettings({ volume: 4 }).volume).toBe(1);
    expect(normalizePlayerSettings({ volume: -2 }).volume).toBe(0);
    expect(normalizePlayerSettings({ volume: Number.NaN }).volume).toBe(1);
    expect(normalizePlayerSettings({ volume: 'loud' }).volume).toBe(1);
  });

  it('returns defaults for non-object saved values', () => {
    expect(normalizePlayerSettings(null)).toEqual(normalizePlayerSettings({}));
    expect(normalizePlayerSettings([])).toEqual(normalizePlayerSettings({}));
  });
});
