// Minimal IndexedDB key/value store used for poster frames.
// Posters are ~20–40 KB each, so IndexedDB is the right home (localStorage
// would blow its 5 MB budget after a few dozen videos).

const DB_NAME = 'mycinema';
const DB_VERSION = 1;
const STORE = 'posters';

let dbPromise = null;

function openDb() {
  if (dbPromise) return dbPromise;
  dbPromise = new Promise((resolve, reject) => {
    if (typeof indexedDB === 'undefined') {
      reject(new Error('IndexedDB unavailable'));
      return;
    }
    const request = indexedDB.open(DB_NAME, DB_VERSION);
    request.onupgradeneeded = () => {
      const db = request.result;
      if (!db.objectStoreNames.contains(STORE)) db.createObjectStore(STORE);
    };
    request.onsuccess = () => resolve(request.result);
    request.onerror = () => reject(request.error || new Error('IndexedDB open failed'));
  }).catch((error) => {
    dbPromise = null;
    throw error;
  });
  return dbPromise;
}

function run(mode, action) {
  return openDb().then(
    (db) =>
      new Promise((resolve, reject) => {
        const tx = db.transaction(STORE, mode);
        const store = tx.objectStore(STORE);
        let request;
        try {
          request = action(store);
        } catch (error) {
          reject(error);
          return;
        }
        tx.oncomplete = () => resolve(request?.result);
        tx.onerror = () => reject(tx.error);
        tx.onabort = () => reject(tx.error);
      })
  );
}

export async function idbGet(key) {
  try {
    return await run('readonly', (store) => store.get(key));
  } catch {
    return null;
  }
}

export async function idbSet(key, value) {
  try {
    await run('readwrite', (store) => store.put(value, key));
    return true;
  } catch {
    return false;
  }
}

export async function idbDelete(key) {
  try {
    await run('readwrite', (store) => store.delete(key));
  } catch {
    /* ignore */
  }
}

export async function idbClear() {
  try {
    await run('readwrite', (store) => store.clear());
  } catch {
    /* ignore */
  }
}
