import { useEffect, useState, type ReactNode } from 'react';
import { fullName, request, schemaPath, studio, type DataObject, type ObjectInfo } from './client';

function useList<T>(path: string, active: boolean, revision: number) {
  const [list, setList] = useState<T[]>([]);
  const [state, setState] = useState('Loading…');
  useEffect(() => {
    if (!active) return;
    let current = true;
    setState('Loading…');
    request<T[]>(path).then(items => {
      if (current) {
        setList(items);
        setState(items.length ? '' : 'No objects found.');
      }
    }).catch(error => { if (current) setState(error.message); });
    return () => { current = false; };
  }, [path, active, revision]);
  return { list, state };
}

function Branch({ label, kind, open, toggle, children }: {
  label: string; kind: string; open: boolean; toggle: () => void; children: ReactNode;
}) {
  return <li>
    <button className="tree-item" aria-expanded={open} onClick={toggle}>
      <span className="caret">{open ? '▾' : '▸'}</span><span className="tree-icon">{kind}</span>{label}
    </button>
    {open && <ul>{children}</ul>}
  </li>;
}

type TreeProps = {
  revision: number;
  filter: string;
  selected: string;
  select: (object: DataObject) => void;
  expanded: ReadonlySet<string>;
  toggle: (key: string) => void;
};

function SchemaBranch({ catalog, schema, tree }: { catalog: string; schema: string; tree: TreeProps }) {
  const key = `${catalog}.${schema}`;
  const open = tree.expanded.has(key);
  const { list, state } = useList<ObjectInfo>(schemaPath(catalog, schema) + '/objects', open, tree.revision);
  return <Branch label={schema} kind="▱" open={open} toggle={() => tree.toggle(key)}>
    {state && <li className="tree-note">{state}</li>}
    {list.filter(item => fullName({ catalog, schema, name: item.name }).includes(tree.filter)).map(item => {
      const object = { ...item, catalog, schema };
      return <li key={item.name}><button
        className={`tree-item leaf ${tree.selected === fullName(object) ? 'selected' : ''}`}
        onClick={() => tree.select(object)} title={fullName(object)}>
        <span className="tree-icon">{item.type === 'VIEW' ? '◇' : '▦'}</span>{item.name}
      </button></li>;
    })}
  </Branch>;
}

function CatalogBranch({ catalog, tree }: { catalog: string; tree: TreeProps }) {
  const open = tree.expanded.has(catalog);
  const { list, state } = useList<string>(`${studio}/catalogs/${encodeURIComponent(catalog)}/schemas`, open, tree.revision);
  return <Branch label={catalog} kind="▤" open={open} toggle={() => tree.toggle(catalog)}>
    {state && <li className="tree-note">{state}</li>}
    {list.map(schema => <SchemaBranch key={schema} catalog={catalog} schema={schema} tree={tree} />)}
  </Branch>;
}

export function Explorer({ revision, selected, select, refresh, expanded, toggle }: Omit<TreeProps, 'filter'> & {
  refresh: () => void;
}) {
  const [filter, setFilter] = useState('');
  const { list, state } = useList<string>(studio + '/catalogs', true, revision);
  const tree = { revision, filter: filter.trim().toLowerCase(), selected, select, expanded, toggle };
  return <aside className="explorer" aria-label="Database explorer">
    <div className="panel-heading"><h2>Explorer</h2><button onClick={refresh} aria-label="Refresh explorer">↻</button></div>
    <div className="search"><input aria-label="Filter expanded objects" placeholder="Filter expanded objects" value={filter} onChange={event => setFilter(event.target.value)} /></div>
    <div className="connection-label"><span className="indicator" />Trino catalogs</div>
    <ul className="tree">
      {state && <li className="tree-note">{state}</li>}
      {list.map(catalog => <CatalogBranch key={catalog} catalog={catalog} tree={tree} />)}
    </ul>
  </aside>;
}
