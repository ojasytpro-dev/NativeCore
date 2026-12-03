export const mobileTasks = [
  { id: 'check-expo', title: 'Check Expo dependencies', detail: 'Check SDK compatibility without changing packages', requires: 'expo' },
  { id: 'typecheck', title: 'Type-check project', detail: 'Run the project’s TypeScript compiler without emitting files', requires: 'typescript' },
  { id: 'export-web', title: 'Export Expo Web', detail: 'Build the web app into the project’s dist folder', requires: 'expo' },
  { id: 'build-android', title: 'Build Android development app', detail: 'Generate native files if needed and install the debug app', requires: 'expo' },
] as const;

export type MobileTask = typeof mobileTasks[number];
