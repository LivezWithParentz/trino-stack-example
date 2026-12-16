import { useEffect, useRef, useState, type FormEvent } from 'react';
import { createRoot } from 'react-dom/client';
import { Editor } from './Editor';
import { Explorer } from './Explorer';
import { fullName, request, schemaPath, studio, tableQuery, viewPath,
  type Column, type DataObject, type Preview, type Target, type View } from './client';
import './studio.css';

type DocumentState = { object: DataObject; original: string; saved?: View; isNew?: boolean };
type Message = { text: string; error?: boolean };
const template = 'SELECT w.well_id AS id, w.well_name, w.status, o.operator_name\n'
  + 'FROM assets.public.wells w\n'
  + 'LEFT JOIN registry.public.operators o ON w.operator_id = o.operator_id\n';

function App() {
  const [documentState, setDocument] = useState<DocumentState>();
  const [sql, setSql] = useState('');
  const [columns, setColumns] = useState<Column[]>([]);
  const [result, setResult] = useState<Preview>();
  const [rest, setRest] = useState('');
  const [activeTab, setTab] = useState<'results' | 'messages' | 'rest'>('results');
  const [message, setMessage] = useState<Message>();
  const [busy, setBusy] = useState('');
  const lock = useRef(false);
  const [revision, setRevision] = useState(0);
  const [expanded, setExpanded] = useState<ReadonlySet<string>>(new Set(['virtual', 'virtual.api_publish']));
  const [targets, setTargets] = useState<Target[]>();
  const [targetIndex, setTargetIndex] = useState(0);
  const [newName, setNewName] = useState('');
  const [showDdl, setShowDdl] = useState(false);

  const dirty = documentState !== undefined && (documentState.isNew || sql !== documentState.original);
  const editable = !!(documentState?.isNew || documentState?.saved?.editable);
  const endpoint = documentState?.saved?.endpoint;
  const selected = documentState ? fullName(documentState.object) : '';

  useEffect(() => {
    if (!dirty) return;
    const preventLoss = (event: BeforeUnloadEvent) => { event.preventDefault(); event.returnValue = ''; };
    window.addEventListener('beforeunload', preventLoss);
    return () => window.removeEventListener('beforeunload', preventLoss);
  }, [dirty]);

  function allowNavigate() {
    return !dirty || window.confirm('Discard unsaved view changes?');
  }

  async function perform(label: string, operation: () => Promise<void>) {
    if (lock.current) return;
    lock.current = true;
    setBusy(label);
    try {
      await operation();
    } catch (error) {
      setMessage({ text: error instanceof Error ? error.message : 'Request failed.', error: true });
      setTab('messages');
    } finally {
      lock.current = false;
      setBusy('');
    }
  }

  function resetPanels() {
    setColumns([]);
    setResult(undefined);
    setRest('');
    setMessage(undefined);
    setShowDdl(false);
    setTab('results');
  }

  async function inspect(object: DataObject) {
    if (!allowNavigate()) return;
    await perform('Opening object…', async () => {
      const [metadata, saved] = await Promise.all([
        request<Column[]>(schemaPath(object.catalog, object.schema) + '/objects/' + encodeURIComponent(object.name) + '/columns'),
        object.type === 'VIEW' ? request<View>(viewPath(object)) : Promise.resolve(undefined),
      ]);
      const original = saved?.sql ?? tableQuery(object);
      resetPanels();
      setDocument({ object, original, saved });
      setColumns(metadata);
      setSql(original);
    });
  }

  async function newView() {
    if (!allowNavigate()) return;
    await perform('Loading destinations…', async () => {
      setTargets(await request<Target[]>(studio + '/targets'));
      setTargetIndex(0);
      setNewName('');
    });
  }

  function startDraft(event: FormEvent) {
    event.preventDefault();
    const target = targets?.[targetIndex];
    if (!target) return;
    resetPanels();
    setDocument({ object: { ...target, name: newName, type: 'VIEW', editable: true }, original: template, isNew: true });
    setSql(template);
    setTargets(undefined);
  }

  function validate() {
    void perform('Validating…', async () => {
      await request(studio + '/queries/validate', 'POST', { sql });
      setMessage({ text: 'Trino validated the query.' });
      setTab('messages');
    });
  }

  function preview() {
    if (!documentState || showDdl) return;
    void perform('Running preview…', async () => {
      setResult(await request<Preview>(studio + '/queries/preview', 'POST', { sql }));
      setTab('results');
    });
  }

  function save() {
    if (!documentState || !editable || !dirty || showDdl) return;
    void perform('Saving view…', async () => {
      const { object, isNew } = documentState;
      const saved = isNew
        ? await request<View>(studio + '/views', 'POST', { ...object, sql })
        : await request<View>(viewPath(object), 'PUT', { sql, expectedDefinitionHash: documentState.saved?.definitionHash });
      setSql(saved.sql);
      setDocument({ object, original: saved.sql, saved });
      setResult(undefined);
      setRest('');
      setColumns([]);
      setRevision(value => value + 1);
      setExpanded(value => new Set([...value, object.catalog, `${object.catalog}.${object.schema}`]));
      setMessage({ text: saved.endpoint ? 'View saved and published.' : saved.publicationChecked
        ? 'View saved.' : 'View saved. Publication discovery is temporarily unavailable.' });
      setTab('messages');
      setColumns(await request<Column[]>(schemaPath(object.catalog, object.schema) + '/objects/' + encodeURIComponent(object.name) + '/columns'));
    });
  }

  const shortcuts = useRef({ preview, save });
  shortcuts.current = { preview, save };
  useEffect(() => {
    const handler = (event: KeyboardEvent) => {
      if (!(event.ctrlKey || event.metaKey)) return;
      if (event.key === 'Enter') { event.preventDefault(); shortcuts.current.preview(); }
      if (event.key.toLowerCase() === 's') { event.preventDefault(); shortcuts.current.save(); }
    };
    window.addEventListener('keydown', handler, true);
    return () => window.removeEventListener('keydown', handler, true);
  }, []);

  function testEndpoint() {
    if (!endpoint) return;
    void perform('Calling published endpoint…', async () => {
      setRest(JSON.stringify(await request(endpoint + '?limit=10'), null, 2));
      setTab('rest');
    });
  }

  return <>
    <header className="masthead">
      <div className="brand-icon" aria-hidden="true">▧</div>
      <h1>Trino Data Studio</h1>
      <div className="header-links"><a href="/q/swagger-ui/">Swagger UI ↗</a><a href="http://127.0.0.1:8080/ui/">Trino ↗</a></div>
    </header>
    <main className="workspace">
      <Explorer revision={revision} selected={selected} select={inspect} refresh={() => setRevision(value => value + 1)}
        expanded={expanded} toggle={key => setExpanded(previous => {
          const next = new Set(previous);
          if (next.has(key)) next.delete(key); else next.add(key);
          return next;
        })} />
      <section className="workbench" aria-label="SQL workbench">
        <div className="toolbar">
          <button className="primary" onClick={newView} disabled={!!busy}>＋ New view</button>
          <button onClick={validate} disabled={!!busy || !sql || showDdl}>Validate</button>
          <button onClick={preview} disabled={!!busy || !sql || showDdl} title="Ctrl+Enter">▷ Preview</button>
          <button onClick={save} disabled={!!busy || !editable || !dirty || showDdl} title="Ctrl+S">Save view</button>
        </div>
        <div className="document-tab"><span className="tree-icon">{documentState?.object.type === 'VIEW' ? '◇' : '▦'}</span>
          <strong>{selected || 'SQL workbench'}</strong>
          {dirty && <span className="unsaved">● Unsaved</span>}
          {documentState && !editable && <span className="muted">Read-only</span>}
          {documentState?.saved && <button onClick={() => setShowDdl(value => !value)}>{showDdl ? 'Query' : 'Show DDL'}</button>}
        </div>
        <div className="editor-region">
          {documentState
            ? <Editor sql={showDdl ? documentState.saved?.ddl ?? sql : sql} readOnly={!editable || showDdl || !!busy}
                onChange={value => { if (!showDdl) setSql(value); }} />
            : <div className="empty-editor"><div aria-hidden="true">◇</div><h2>Open a database object</h2>
              <p>Browse a catalog to inspect a table or view, or create a new SQL view.</p></div>}
        </div>
        <section className="results" aria-label="Query output">
          <div className="output-bar">
            <div role="tablist" aria-label="Output">
              {(['results', 'messages', 'rest'] as const).map(tab => <button key={tab} role="tab"
                aria-selected={activeTab === tab} onClick={() => setTab(tab)}>
                {{ results: 'Results', messages: 'Messages', rest: 'REST response' }[tab]}
              </button>)}
            </div>
            {activeTab === 'results' && result && <span>{result.rows.length}{result.truncated ? '+' : ''} rows · {result.elapsedMs} ms</span>}
          </div>
          <div className="output-body">
            {activeTab === 'results' && (result ? <table><thead><tr><th scope="col">#</th>
              {result.columns.map((column, index) => <th scope="col" key={index}>{column.name}</th>)}</tr></thead>
              <tbody>{result.rows.map((row, index) => <tr key={index}><td>{index + 1}</td>
                {row.map((value, column) => <td key={column}>
                  {value === null ? <span className="null">NULL</span> : typeof value === 'object' ? JSON.stringify(value) : String(value)}
                </td>)}</tr>)}</tbody>
            </table> : <p>Run a preview to see query results.</p>)}
            {activeTab === 'messages' && <p role={message?.error ? 'alert' : 'status'} className={message?.error ? 'error' : ''}>
              {message?.text ?? 'No messages yet.'}</p>}
            {activeTab === 'rest' && (rest ? <pre>{rest}</pre> : <p>Test a published endpoint to see its JSON response.</p>)}
          </div>
        </section>
      </section>
      <aside className="inspector" aria-label="Object inspector">
        <div className="panel-heading"><h2>Object details</h2></div>
        {documentState ? <>
          <div className="object-summary"><span>{documentState.object.type}</span><strong>{documentState.object.name}</strong>
            <small>{documentState.object.catalog}.{documentState.object.schema}</small></div>
          <h3>Columns</h3>
          <ul className="column-list">{columns.map(column => <li key={column.name}>
            <strong>{column.name}</strong><code>{column.type}</code>
          </li>)}</ul>
          {!columns.length && <p>Save the view to inspect its columns.</p>}
          <section className="endpoint">
            <h3>REST endpoint</h3>
            {endpoint ? <>
              <label>GET <input aria-label="REST endpoint URL" readOnly value={window.location.origin + endpoint} onFocus={event => event.target.select()} /></label>
              <button onClick={testEndpoint} disabled={!!busy}>Test endpoint</button>
              <p>Changing published columns can affect API consumers.</p>
            </> : <p>{documentState.saved?.publicationChecked === false
              ? 'Publication status is unavailable.'
              : 'Published views need an integer id in the publishing schema.'}</p>}
          </section>
        </> : <p>Select an object to inspect its columns and publication status.</p>}
      </aside>
    </main>
    <footer className="statusbar" role="status"><span><span className="indicator" />Local workspace</span>
      <span>{busy || 'Ctrl+Enter preview · Ctrl+S save'}</span></footer>
    {targets && <div className="modal-backdrop" onKeyDown={event => { if (event.key === 'Escape') setTargets(undefined); }}>
      <form className="modal" role="dialog" aria-modal="true" aria-label="New SQL view" onSubmit={startDraft}>
        <h2>New SQL view</h2>
        <label>Destination<select value={targetIndex} onChange={event => setTargetIndex(Number(event.target.value))}>
          {targets.map((target, index) => <option key={index} value={index}>{target.catalog}.{target.schema}</option>)}
        </select></label>
        <label>View name<input autoFocus required pattern="[a-z][a-z0-9_]{0,62}" value={newName}
          onChange={event => setNewName(event.target.value)} placeholder="operator_wells" /></label>
        <div className="modal-actions"><button type="button" onClick={() => setTargets(undefined)}>Cancel</button>
          <button type="submit" className="primary">Open editor</button></div>
      </form>
    </div>}
  </>;
}

createRoot(document.getElementById('root')!).render(<App />);
