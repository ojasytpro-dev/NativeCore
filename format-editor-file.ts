export async function formatEditorFile(path: string, source: string): Promise<string> {
  if (!/\.(?:tsx?|jsx?|json)$/i.test(path)) return source;
  const [{ format }, { default: estree }] = await Promise.all([
    import('prettier/standalone'),
    import('prettier/plugins/estree'),
  ]);
  const json = /\.json$/i.test(path);
  const { default: parser } = json ? await import('prettier/plugins/babel') : await import('prettier/plugins/typescript');
  return format(source, { parser: json ? 'json' : 'typescript', plugins: [parser, estree], filepath: path });
}
