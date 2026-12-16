import { useEffect, useRef } from 'react';
import { editor } from 'monaco-editor/esm/vs/editor/editor.api.js';
import 'monaco-editor/esm/vs/basic-languages/sql/sql.contribution.js';
import EditorWorker from 'monaco-editor/esm/vs/editor/editor.worker.js?worker';

Object.assign(globalThis, { MonacoEnvironment: { getWorker: () => new EditorWorker() } });

editor.defineTheme('studio-dark', {
  base: 'vs-dark',
  inherit: true,
  rules: [{ token: 'keyword', foreground: '8FCBFF' }, { token: 'string', foreground: 'A7D9A0' }],
  colors: {
    'editor.background': '#111820',
    'editorLineNumber.foreground': '#6D8091',
    'editor.lineHighlightBackground': '#19232D',
    'editorCursor.foreground': '#71E0BA',
    'editor.selectionBackground': '#27445A',
  },
});

export function Editor({ sql, readOnly, onChange }: {
  sql: string; readOnly: boolean; onChange: (sql: string) => void;
}) {
  const element = useRef<HTMLDivElement>(null);
  const instance = useRef<editor.IStandaloneCodeEditor>(null);
  const change = useRef(onChange);
  change.current = onChange;

  useEffect(() => {
    const model = editor.createModel('', 'sql');
    const control = editor.create(element.current!, {
      model, theme: 'studio-dark', automaticLayout: true, scrollBeyondLastLine: false,
      minimap: { enabled: false }, fontSize: 14, lineHeight: 24, padding: { top: 18 },
      ariaLabel: 'SQL editor', tabSize: 2, renderLineHighlight: 'line',
    });
    instance.current = control;
    const subscription = control.onDidChangeModelContent(() => change.current(control.getValue()));
    return () => { subscription.dispose(); control.dispose(); model.dispose(); instance.current = null; };
  }, []);

  useEffect(() => {
    if (instance.current?.getValue() !== sql) instance.current?.setValue(sql);
  }, [sql]);

  useEffect(() => { instance.current?.updateOptions({ readOnly }); }, [readOnly]);

  return <div className="monaco-host" ref={element} />;
}
