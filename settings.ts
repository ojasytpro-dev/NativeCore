export const accents = {
  blue: { label: 'JetBrains Blue', color: '#3574F0', light: '#3574F0' },
  cyan: { label: 'NativeCore Cyan', color: '#38BDF8', light: '#075D84' },
  indigo: { label: 'Electric Indigo', color: '#9295FF', light: '#4846A9' },
} as const;

export const defaults = {
  accent: 'blue' as keyof typeof accents,
  theme: 'dark' as 'dark' | 'oled' | 'light',
  density: 'compact' as 'compact' | 'comfortable',
  fontSize: 13,
  tabSize: 2 as 2 | 4,
  wordWrap: false,
  minimap: false,
  formatOnSave: true,
  lineNumbers: true,
  metroPort: 8081,
  bundlerMode: 'auto' as 'auto' | 'expo' | 'react-native-cli',
  androidSdkPath: '',
  clearCache: false,
  terminalShell: 'powershell' as 'powershell' | 'cmd',
  terminalFontSize: 12.5,
  inlineEnabled: true,
  endpoint: '',
  model: 'qwen2.5-coder',
};

export type Settings = typeof defaults;
export const settingsKey = 'nativecore.settings';

function option<T>(value: unknown, options: readonly T[], fallback: T): T {
  return options.find((option) => option === value) ?? fallback;
}

function numberInRange(value: unknown, min: number, max: number, fallback: number) {
  return typeof value === 'number' && Number.isInteger(value) && value >= min && value <= max ? value : fallback;
}

export function readSettings(): Settings {
  try {
    const saved = JSON.parse(localStorage.getItem(settingsKey) ?? '{}') as Partial<Settings> | null;
    if (!saved || typeof saved !== 'object') return defaults;
    const settings = { ...defaults };
    for (const [key, value] of Object.entries(saved)) {
      if (Object.prototype.hasOwnProperty.call(settings, key) && typeof settings[key as keyof Settings] === typeof value) {
        Object.assign(settings, { [key]: value });
      }
    }
    return {
      ...settings,
      accent: option(settings.accent, ['cyan', 'indigo', 'blue'], defaults.accent),
      theme: option(settings.theme, ['dark', 'oled', 'light'], defaults.theme),
      density: option(settings.density, ['compact', 'comfortable'], defaults.density),
      fontSize: numberInRange(settings.fontSize, 12, 20, defaults.fontSize),
      tabSize: option(settings.tabSize, [2, 4], defaults.tabSize),
      metroPort: numberInRange(settings.metroPort, 1, 65535, defaults.metroPort),
      bundlerMode: option(settings.bundlerMode, ['auto', 'expo', 'react-native-cli'], defaults.bundlerMode),
      terminalShell: option(settings.terminalShell, ['powershell', 'cmd'], defaults.terminalShell),
      terminalFontSize: settings.terminalFontSize === 12.5 ? 12.5 : numberInRange(settings.terminalFontSize, 10, 20, defaults.terminalFontSize),
      endpoint: saved.endpoint === undefined ? localStorage.getItem('nativecore.inlineEndpoint') ?? settings.endpoint : settings.endpoint,
      model: saved.model === undefined ? localStorage.getItem('nativecore.inlineModel') ?? settings.model : settings.model,
    };
  } catch {
    return defaults;
  }
}

export function themeAccent(settings: Pick<Settings, 'theme' | 'accent'>) {
  const accent = accents[settings.accent];
  return settings.theme === 'light' ? accent.light : accent.color;
}
