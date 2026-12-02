function windowsPath(path: string) {
  return /^(?:[a-z]:[\\/]|[\\/]{2})/i.test(path);
}

export function displayProjectPath(path: string): string {
  if (!windowsPath(path)) return path.length > 1 ? path.replace(/\/+$/, '') || '/' : path;
  const slashes = path.replace(/\//g, '\\');
  const stripped = /^\\\\\?\\UNC\\/i.test(slashes) ? '\\\\' + slashes.slice(8)
    : slashes.startsWith('\\\\?\\') ? slashes.slice(4) : slashes;
  const clean = stripped.startsWith('\\\\') ? '\\\\' + stripped.replace(/^\\+/, '').replace(/\\+/g, '\\')
    : stripped.replace(/\\+/g, '\\');
  return /^[a-z]:\\+$/i.test(clean) ? clean.slice(0, 3) : clean.replace(/\\+$/, '');
}

export function projectPathKey(path: string): string {
  const normalized = displayProjectPath(path);
  return windowsPath(normalized) ? normalized.toLowerCase() : normalized;
}
