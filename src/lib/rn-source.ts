import ts from 'typescript';

export type StyleValue = string | number;
export type RnStyle = Record<string, StyleValue>;
export interface RnNode {
  name: string;
  line: number;
  column: number;
  style?: string;
  memo?: boolean;
  children: (RnNode | string)[];
}

function sourceFile(path: string, content: string) {
  return ts.createSourceFile(path, content, ts.ScriptTarget.Latest, true, ts.ScriptKind.TSX);
}

function propertyName(node: ts.PropertyName): string | undefined {
  return ts.isIdentifier(node) || ts.isStringLiteral(node) ? node.text : undefined;
}

function styleObjects(file: ts.SourceFile) {
  const styles = new Map<string, ts.ObjectLiteralExpression>();
  for (const statement of file.statements) {
    if (!ts.isVariableStatement(statement)) continue;
    for (const variable of statement.declarationList.declarations) {
      const call = variable.initializer;
      if (!ts.isIdentifier(variable.name) || variable.name.text !== 'styles' || !call || !ts.isCallExpression(call)
        || call.expression.getText(file) !== 'StyleSheet.create') continue;
      const object = call.arguments[0];
      if (!object || !ts.isObjectLiteralExpression(object)) continue;
      for (const property of object.properties) {
        if (!ts.isPropertyAssignment(property) || !ts.isObjectLiteralExpression(property.initializer)) continue;
        const name = propertyName(property.name);
        if (name) styles.set(name, property.initializer);
      }
    }
  }
  return styles;
}

export function readRnSource(path: string, content: string) {
  const file = sourceFile(path, content);
  const position = (node: ts.Node) => {
    const { line, character } = file.getLineAndCharacterOfPosition(node.getStart(file));
    return { line: line + 1, column: character + 1 };
  };

  const jsx = (node: ts.JsxElement | ts.JsxSelfClosingElement | ts.JsxFragment): RnNode => {
    const tag = ts.isJsxElement(node) ? node.openingElement : ts.isJsxSelfClosingElement(node) ? node : undefined;
    const style = tag?.attributes.properties.find((prop): prop is ts.JsxAttribute =>
      ts.isJsxAttribute(prop) && ['style', 'contentContainerStyle'].includes(prop.name.getText(file)));
    const expression = style?.initializer && ts.isJsxExpression(style.initializer) ? style.initializer.expression : undefined;
    const styleMatch = expression?.getText(file).match(/\bstyles\.([\w$]+)/);
    const children = ts.isJsxSelfClosingElement(node) ? [] : node.children.flatMap((child): (RnNode | string)[] => {
      if (ts.isJsxText(child)) {
        const text = child.getText(file).replace(/\s+/g, ' ').trim();
        return text ? [text] : [];
      }
      if (ts.isJsxExpression(child)) return child.expression ? ['{' + child.expression.getText(file) + '}'] : [];
      return [jsx(child)];
    });
    return { name: tag?.tagName.getText(file) ?? 'Fragment', ...position(node), style: styleMatch?.[1], children };
  };

  const roots: RnNode[] = [];
  const walk = (node: ts.Node) => {
    if (ts.isJsxElement(node) || ts.isJsxSelfClosingElement(node) || ts.isJsxFragment(node)) {
      let owner: ts.Node | undefined = node.parent;
      while (owner && !ts.isFunctionDeclaration(owner) && !ts.isVariableDeclaration(owner)) owner = owner.parent;
      const root = jsx(node);
      if (owner && (ts.isFunctionDeclaration(owner) || ts.isVariableDeclaration(owner)) && owner.name) {
        const init = ts.isVariableDeclaration(owner) ? owner.initializer : undefined;
        const memo = init && ts.isCallExpression(init) && /(?:^|\.)memo$/.test(init.expression.getText(file));
        roots.push({ name: owner.name.getText(file), ...position(owner), memo: Boolean(memo), children: [root] });
      } else roots.push(root);
      return;
    }
    ts.forEachChild(node, walk);
  };
  walk(file);

  const styles: Record<string, RnStyle> = {};
  for (const [name, object] of styleObjects(file)) {
    styles[name] = {};
    for (const property of object.properties) {
      if (!ts.isPropertyAssignment(property)) continue;
      const key = propertyName(property.name);
      if (!key) continue;
      const value = property.initializer;
      if (ts.isStringLiteral(value)) styles[name][key] = value.text;
      else if (ts.isNumericLiteral(value)) styles[name][key] = Number(value.text);
      else if (ts.isPropertyAccessExpression(value)) styles[name][key] = value.getText(file);
    }
  }
  return { roots, styles };
}

export function updateRnStyle(path: string, content: string, style: string, key: string, value: StyleValue): string {
  const file = sourceFile(path, content);
  const object = styleObjects(file).get(style);
  if (!object || !/^[a-zA-Z]\w*$/.test(key)) return content;
  const property = object.properties.find((item): item is ts.PropertyAssignment =>
    ts.isPropertyAssignment(item) && propertyName(item.name) === key);
  const literal = typeof value === 'number' ? String(value) : JSON.stringify(value);
  if (property) {
    return content.slice(0, property.initializer.getStart(file)) + literal + content.slice(property.initializer.end);
  }
  const start = object.getStart(file) + 1;
  return content.slice(0, start) + '\n    ' + key + ': ' + literal + ',' + content.slice(start);
}

export type RnDocument = ReturnType<typeof readRnSource>;
