export const studio = '/api/v1/studio';
export type Target = { catalog: string; schema: string };
export type ObjectInfo = { name: string; type: string; editable: boolean };
export type DataObject = Target & ObjectInfo;
export type Column = { name: string; type: string };
export type View = {
  ddl: string;
  sql: string;
  definitionHash: string;
  editable: boolean;
  endpoint: string | null;
  publicationChecked: boolean;
};
export type Preview = {
  columns: Column[];
  rows: unknown[][];
  elapsedMs: number;
  truncated: boolean;
};

export async function request<T>(path: string, method = 'GET', body?: unknown): Promise<T> {
  const response = await fetch(path, {
    method,
    ...(body === undefined ? {} : {
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(body),
    }),
  });
  if (!response.ok) {
    const detail = await response.json().catch(() => null);
    throw new Error(detail?.error ?? `Request failed (HTTP ${response.status}).`);
  }
  return response.json();
}

export function schemaPath(catalog: string, schema: string) {
  return `${studio}/catalogs/${encodeURIComponent(catalog)}/schemas/${encodeURIComponent(schema)}`;
}

export function fullName(object: Target & { name: string }) {
  return `${object.catalog}.${object.schema}.${object.name}`;
}

export function viewPath(object: DataObject) {
  return `${studio}/views/${[object.catalog, object.schema, object.name].map(encodeURIComponent).join('/')}`;
}

export function tableQuery(object: DataObject) {
  return 'SELECT *\nFROM ' + [object.catalog, object.schema, object.name]
    .map(part => '"' + part.replaceAll('"', '""') + '"').join('.') + '\n';
}
