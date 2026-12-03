import type {
  AssetItem,
  DeviceTarget,
  FileNode,
  LogEntry,
  MetroLine,
  NpmScript,
  ProjectMetadata,
} from '../types/ide';

export const DEFAULT_PROJECT: ProjectMetadata = {
  name: 'NativeCoreApp',
  path: 'C:\\Users\\Dev\\NativeCoreApp',
  gitBranch: 'main',
  framework: 'expo',
};

export const MOCK_FILE_CONTENTS: Record<string, string> = {
  'App.tsx': `import React from 'react';
import { SafeAreaView, StatusBar, StyleSheet } from 'react-native';
import { HomeScreen } from './src/screens/HomeScreen';
import { Colors } from './src/theme/tokens';

export default function App(): React.JSX.Element {
  return (
    <SafeAreaView style={styles.root}>
      <StatusBar barStyle="light-content" backgroundColor={Colors.canvas} />
      <HomeScreen />
    </SafeAreaView>
  );
}

const styles = StyleSheet.create({
  root: {
    flex: 1,
    backgroundColor: Colors.canvas,
  },
});
`,
  'src/screens/HomeScreen.tsx': `import React, { useState } from 'react';
import { Pressable, ScrollView, StyleSheet, Text, View } from 'react-native';
import { DeviceCard } from '../components/DeviceCard';
import { Colors, Spacing } from '../theme/tokens';

export function HomeScreen(): React.JSX.Element {
  const [pulseCount, setPulseCount] = useState(0);

  return (
    <ScrollView contentContainerStyle={styles.container}>
      <View style={styles.header}>
        <Text style={styles.badge}>NATIVECORE PREVIEW</Text>
        <Text style={styles.title}>Expo SDK 58 • Fabric</Text>
        <Text style={styles.subtitle}>
          Fast Refresh active on Metro :8081
        </Text>
      </View>

      <DeviceCard
        name="Pixel 8 Pro"
        connected
      />

      <Pressable
        accessibilityRole="button"
        onPress={() => setPulseCount((count) => count + 1)}
        style={({ pressed }) => [
          styles.button,
          pressed && styles.buttonPressed,
        ]}
      >
        <Text style={styles.buttonText}>
          Send test pulse ({pulseCount})
        </Text>
      </Pressable>
    </ScrollView>
  );
}

const styles = StyleSheet.create({
  container: {
    padding: Spacing.lg,
    gap: Spacing.md,
  },
  header: {
    gap: 6,
    marginBottom: Spacing.sm,
  },
  badge: {
    color: Colors.accent,
    fontSize: 11,
    fontWeight: '700',
    letterSpacing: 1.2,
  },
  title: {
    color: Colors.textPrimary,
    fontSize: 22,
    fontWeight: '700',
  },
  subtitle: {
    color: Colors.textMuted,
    fontSize: 13,
  },
  button: {
    backgroundColor: Colors.accent,
    paddingVertical: 14,
    borderRadius: 12,
    alignItems: 'center',
  },
  buttonPressed: {
    opacity: 0.85,
  },
  buttonText: {
    color: '#FFFFFF',
    fontWeight: '600',
    fontSize: 14,
  },
});
`,
  'src/components/DeviceCard.tsx': `import React from 'react';
import { StyleSheet, Text, View } from 'react-native';
import { Colors } from '../theme/tokens';

interface DeviceCardProps {
  name: string;
  connected: boolean;
}

export function DeviceCard({ name, connected }: DeviceCardProps) {
  return (
    <View style={styles.card}>
      <View style={styles.row}>
        <View style={[styles.dot, connected ? styles.online : styles.offline]} />
        <Text style={styles.title}>{name}</Text>
      </View>
      <Text style={styles.meta}>
        {connected ? 'Device ready' : 'Waiting for device'}
      </Text>
    </View>
  );
}

const styles = StyleSheet.create({
  card: {
    backgroundColor: Colors.surface,
    borderColor: Colors.border,
    borderWidth: 1,
    borderRadius: 12,
    padding: 16,
    gap: 6,
  },
  row: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 8,
  },
  dot: {
    width: 8,
    height: 8,
    borderRadius: 4,
  },
  online: {
    backgroundColor: '#3FB950',
  },
  offline: {
    backgroundColor: '#8B949E',
  },
  title: {
    color: Colors.textPrimary,
    fontSize: 15,
    fontWeight: '600',
  },
  meta: {
    color: Colors.textMuted,
    fontSize: 12,
  },
});
`,
  'src/theme/tokens.ts': `export const Colors = {
  canvas: '#131417',
  surface: '#1E1F22',
  border: '#2B2D30',
  accent: '#3574F0',
  textPrimary: '#ECEDF0',
  textMuted: '#8B949E',
} as const;

export const Spacing = {
  sm: 8,
  md: 14,
  lg: 20,
} as const;
`,
  'package.json': `{
  "name": "nativecore-app",
  "version": "1.0.0",
  "main": "expo/AppEntry.js",
  "scripts": {
    "start": "expo start",
    "android": "expo run:android",
    "ios": "expo run:ios",
    "lint": "eslint . --ext .ts,.tsx",
    "typecheck": "tsc --noEmit",
    "test": "jest --watchAll=false"
  },
  "dependencies": {
    "expo": "~53.0.0",
    "react": "19.0.0",
    "react-native": "0.78.0"
  },
  "devDependencies": {
    "@types/react": "~19.0.0",
    "typescript": "~5.8.0"
  }
}
`,
  'app.json': `{
  "expo": {
    "name": "NativeCoreApp",
    "slug": "nativecore-app",
    "version": "1.0.0",
    "orientation": "portrait",
    "icon": "./assets/icon.png",
    "userInterfaceStyle": "dark",
    "android": {
      "package": "com.nativecore.demo"
    }
  }
}
`,
  'tsconfig.json': `{
  "extends": "expo/tsconfig.base",
  "compilerOptions": {
    "strict": true,
    "jsx": "react-jsx"
  }
}
`,
};

export const MOCK_FILE_TREE: FileNode[] = [
  {
    id: 'folder-src',
    name: 'src',
    path: 'src',
    kind: 'folder',
    children: [
      {
        id: 'folder-screens',
        name: 'screens',
        path: 'src/screens',
        kind: 'folder',
        children: [
          {
            id: 'file-home',
            name: 'HomeScreen.tsx',
            path: 'src/screens/HomeScreen.tsx',
            kind: 'file',
            language: 'typescript',
          },
        ],
      },
      {
        id: 'folder-components',
        name: 'components',
        path: 'src/components',
        kind: 'folder',
        children: [
          {
            id: 'file-device-card',
            name: 'DeviceCard.tsx',
            path: 'src/components/DeviceCard.tsx',
            kind: 'file',
            language: 'typescript',
          },
        ],
      },
      {
        id: 'folder-theme',
        name: 'theme',
        path: 'src/theme',
        kind: 'folder',
        children: [
          {
            id: 'file-tokens',
            name: 'tokens.ts',
            path: 'src/theme/tokens.ts',
            kind: 'file',
            language: 'typescript',
          },
        ],
      },
    ],
  },
  {
    id: 'file-app',
    name: 'App.tsx',
    path: 'App.tsx',
    kind: 'file',
    language: 'typescript',
  },
  {
    id: 'file-app-json',
    name: 'app.json',
    path: 'app.json',
    kind: 'file',
    language: 'json',
  },
  {
    id: 'file-package-json',
    name: 'package.json',
    path: 'package.json',
    kind: 'file',
    language: 'json',
  },
  {
    id: 'file-tsconfig',
    name: 'tsconfig.json',
    path: 'tsconfig.json',
    kind: 'file',
    language: 'json',
  },
];

export const MOCK_NPM_SCRIPTS: NpmScript[] = [
  { name: 'start', command: 'expo start', description: 'Start Metro bundler' },
  { name: 'android', command: 'expo run:android', description: 'Build & run Android' },
  { name: 'ios', command: 'expo run:ios', description: 'Build & run iOS' },
  { name: 'typecheck', command: 'tsc --noEmit', description: 'Run TypeScript check' },
  { name: 'lint', command: 'eslint . --ext .ts,.tsx', description: 'Lint source files' },
  { name: 'test', command: 'jest --watchAll=false', description: 'Run unit tests' },
];

export const MOCK_ASSETS: AssetItem[] = [
  {
    id: 'asset-1',
    name: 'icon.png',
    path: 'assets/icon.png',
    type: 'image',
    size: '42 KB',
    dimensions: '1024×1024',
  },
  {
    id: 'asset-2',
    name: 'splash-dark.png',
    path: 'assets/splash-dark.png',
    type: 'image',
    size: '118 KB',
    dimensions: '1284×2778',
  },
  {
    id: 'asset-3',
    name: 'JetBrainsMono-Regular.ttf',
    path: 'assets/fonts/JetBrainsMono-Regular.ttf',
    type: 'font',
    size: '274 KB',
  },
  {
    id: 'asset-4',
    name: 'pulse-loader.json',
    path: 'assets/lottie/pulse-loader.json',
    type: 'lottie',
    size: '14 KB',
  },
];

export const MOCK_DEVICES: DeviceTarget[] = [
  {
    id: 'Pixel_10_API_36_1',
    name: 'Pixel 10',
    systemImage: 'Android 16.0 (Baklava) | x86_64',
    type: 'avd',
    platform: 'android',
    apiLevel: 'API 36.1',
    state: 'offline',
    resolution: '1344×2992',
  },
  {
    id: 'Pixel_7_Fold_API_34',
    name: 'Pixel Fold (AVD)',
    type: 'avd',
    platform: 'android',
    apiLevel: 'API 34',
    state: 'offline',
    resolution: '2208×1840',
  },
  {
    id: 'R5CX1234ABC',
    name: 'Galaxy S24 Ultra (USB)',
    type: 'physical',
    platform: 'android',
    apiLevel: 'API 35',
    state: 'offline',
    resolution: '1440×3120',
  },
];

export const DEMO_GIT_STATUS: Readonly<Record<string, 'modified' | 'untracked'>> = {
  'src/screens/HomeScreen.tsx': 'modified',
  'src/components/DeviceCard.tsx': 'untracked',
};

export const INITIAL_METRO_LINES: MetroLine[] = [
  {
    id: 'm1',
    timestamp: '14:38:10',
    type: 'info',
    text: 'METRO   Expo SDK 58 • Fabric • Hermes',
  },
  {
    id: 'm2',
    timestamp: '14:38:11',
    type: 'info',
    text: 'READY   Listening on http://localhost:8081',
  },
  {
    id: 'm3',
    timestamp: '14:38:12',
    type: 'bundle',
    text: 'BUNDLE  ./index.js   412ms · 642 modules',
  },
  {
    id: 'm4',
    timestamp: '14:38:13',
    type: 'info',
    text: 'LOG     Fast Refresh enabled on :8081',
  },
];

export const INITIAL_LOGCAT_ENTRIES: LogEntry[] = [
  {
    id: 'l1',
    timestamp: '14:38:12.104',
    level: 'info',
    tag: 'ReactNative',
    message: 'Initializing CatalystInstance with HermesJSRuntime',
  },
  {
    id: 'l2',
    timestamp: '14:38:12.418',
    level: 'js',
    tag: 'ReactNativeJS',
    message: 'Running "main" with {"rootTag":1,"initialProps":{}}',
  },
  {
    id: 'l3',
    timestamp: '14:38:12.890',
    level: 'warn',
    tag: 'ExpoModules',
    message: 'SafeAreaView initial metrics settled after 16ms',
  },
  {
    id: 'l4',
    timestamp: '14:38:13.022',
    level: 'js',
    tag: 'ReactNativeJS',
    message: '[HomeScreen] Mounted DeviceCard preview',
  },
  {
    id: 'l5',
    timestamp: '14:38:14.115',
    level: 'error',
    tag: 'OkHttp',
    message: 'DevServer Inspector socket reconnecting on ws://10.0.2.2:8081/inspector/device',
  },
];
