const languages: Readonly<Record<string, { id: string; label: string } | undefined>> = {
  ts: { id: 'typescript', label: 'TypeScript' },
  tsx: { id: 'typescript', label: 'TypeScript JSX' },
  js: { id: 'javascript', label: 'JavaScript' },
  jsx: { id: 'javascript', label: 'JavaScript JSX' },
  mjs: { id: 'javascript', label: 'JavaScript' },
  cjs: { id: 'javascript', label: 'JavaScript' },
  json: { id: 'json', label: 'JSON' },
  kt: { id: 'kotlin', label: 'Kotlin' },
  kts: { id: 'kotlin', label: 'Kotlin' },
  java: { id: 'java', label: 'Java' },
  xml: { id: 'xml', label: 'XML' },
  gradle: { id: 'groovy', label: 'Groovy (Gradle)' },
  groovy: { id: 'groovy', label: 'Groovy' },
  md: { id: 'markdown', label: 'Markdown' },
  css: { id: 'css', label: 'CSS' },
  html: { id: 'html', label: 'HTML' },
  rs: { id: 'rust', label: 'Rust' },
};

export function editorLanguage(name: string, fallback = 'plaintext') {
  const extension = name.match(/\.([^.]+)$/)?.[1].toLowerCase();
  return (extension && Object.prototype.hasOwnProperty.call(languages, extension) ? languages[extension] : undefined)
    ?? { id: fallback, label: fallback === 'plaintext' ? 'Plain Text' : fallback };
}
