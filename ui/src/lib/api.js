async function json(res) {
  if (!res.ok) {
    let msg = res.statusText;
    try { msg = (await res.json()).error || msg; } catch { /* not json */ }
    throw new Error(msg);
  }
  return res.status === 204 ? null : res.json();
}

const send = (method) => (url, body) =>
  fetch(url, { method, headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body ?? {}) }).then(json);
const post = send('POST');
const patch = send('PATCH');
const put = send('PUT');

export const api = {
  status: () => fetch('/api/status').then(json),
  sources: () => fetch('/api/sources').then(json),
  search: ({ q, kinds, collection, board, sort, offset, limit, facets }, signal) => {
    const p = new URLSearchParams({ q: q || '', sort: sort || 'relevance', offset: String(offset || 0), limit: String(limit || 120) });
    if (kinds) p.set('kinds', kinds);
    if (facets) p.set('facets', '1');
    if (collection) p.set('collection', String(collection));
    if (board) p.set('board', String(board));
    return fetch('/api/search?' + p, { signal }).then(json);
  },
  asset: (id) => fetch(`/api/assets/${id}`).then(json),
  like: (id, delta, query) => post(`/api/assets/${id}/likes`, { delta, query }),
  vendor: (req) => post('/api/vendor/snippet', req),
  reveal: (fileId) => post(`/api/files/${fileId}/reveal`),
  scan: () => fetch('/api/scan', { method: 'POST' }).then((r) => r.json()),

  // tags & classification
  updateAsset: (id, fields) => patch(`/api/assets/${id}`, fields),
  editTags: (id, add = [], remove = []) => post(`/api/assets/${id}/tags`, { add, remove }),
  review: (id, accept) => post(`/api/assets/${id}/review`, { accept }),
  bulkTags: (ids, add = [], remove = []) => post('/api/bulk/tags', { ids, add, remove }),
  bulkUpdate: (ids, fields) => post('/api/bulk/update', { ids, ...fields }),
  bulkReview: (ids, accept) => post('/api/bulk/review', { ids, accept }),
  tags: (prefix = '') => fetch('/api/tags?' + new URLSearchParams({ prefix, limit: '200' })).then(json),
  categories: () => fetch('/api/categories').then(json),

  // collections & licenses
  collection: (id) => fetch(`/api/collections/${id}`).then(json),
  renameCollection: (id, name) => patch(`/api/collections/${id}`, { name }),
  license: (cid) => fetch(`/api/collections/${cid}/license`).then(json),
  setLicense: (cid, input) => put(`/api/collections/${cid}/license`, input),
  clearLicense: (cid) => fetch(`/api/collections/${cid}/license`, { method: 'DELETE' }).then(json),
  confirmLicense: (cid) => post(`/api/collections/${cid}/license/confirm`),
  licenseText: (cid) => fetch(`/api/collections/${cid}/license/text`).then((r) => (r.ok ? r.text() : null)),
  catalog: () => fetch('/api/licenses/catalog').then(json),
  licenseQueue: () => fetch('/api/review/licenses').then(json),

  // boards
  boards: () => fetch('/api/boards').then(json),
  board: (id) => fetch(`/api/boards/${id}`).then(json),
  createBoard: (name, ids = []) => post('/api/boards', { name, ids }),
  updateBoard: (id, fields) => patch(`/api/boards/${id}`, fields),
  deleteBoard: (id) => fetch(`/api/boards/${id}`, { method: 'DELETE' }).then(json),
  addToBoard: (id, ids, note = null) => post(`/api/boards/${id}/items`, { ids, note }),
  removeFromBoard: (id, ids) => post(`/api/boards/${id}/items/remove`, { ids }),
  assetBoards: (assetId) => fetch(`/api/assets/${assetId}/boards`).then(json),
};

/** Cached lookups that rarely change. */
let catalogPromise, categoriesPromise;
export const cached = {
  catalog: () => (catalogPromise ??= api.catalog()),
  categories: () => (categoriesPromise ??= api.categories()),
};

export const STATUS_LABEL = {
  confirmed: 'Confirmed',
  detected: 'Detected from license file',
  review: 'Needs review',
  suggested: 'AI suggestion',
  default: 'Store default',
  unknown: 'Unknown',
};

/** Short display name for an SPDX id. */
export function licenseShort(spdx) {
  if (!spdx) return 'No license';
  if (spdx === 'LicenseRef-GameDevMarket-Pro') return 'GDM Pro';
  if (spdx === 'LicenseRef-custom') return 'Custom';
  return spdx.replace(/^LicenseRef-/, '');
}

export const rawUrl = (fileId) => `/api/files/${fileId}/raw`;
export const previewUrl = (fileId) => `/api/files/${fileId}/preview`;
export const thumbUrl = (assetId) => `/api/assets/${assetId}/thumb`;
export const fileThumbUrl = (fileId) => `/api/files/${fileId}/thumb`;

export const BROWSER_IMAGE = new Set(['png', 'jpg', 'jpeg', 'gif', 'webp', 'bmp', 'ico', 'avif', 'svg']);
export const CONVERTIBLE = new Set(['tga', 'tif', 'tiff', 'psd', 'pcx', 'icns']);
export const BROWSER_AUDIO = new Set(['wav', 'ogg', 'mp3', 'm4a', 'flac', 'opus']);

export function formatDuration(ms) {
  if (ms == null) return '';
  const s = ms / 1000;
  if (s < 10) return s.toFixed(2) + 's';
  if (s < 60) return s.toFixed(1) + 's';
  const m = Math.floor(s / 60);
  return `${m}:${String(Math.round(s % 60)).padStart(2, '0')}`;
}

export function formatSize(bytes) {
  if (bytes < 1024) return bytes + ' B';
  if (bytes < 1024 * 1024) return (bytes / 1024).toFixed(1) + ' KB';
  return (bytes / 1024 / 1024).toFixed(1) + ' MB';
}

/** localStorage wrapper that never throws (private windows, blocked storage). */
export const prefs = {
  get(key, fallback) {
    try { const v = localStorage.getItem('gab.' + key); return v == null ? fallback : JSON.parse(v); } catch { return fallback; }
  },
  set(key, value) {
    try { localStorage.setItem('gab.' + key, JSON.stringify(value)); } catch { /* ignore */ }
  },
};
