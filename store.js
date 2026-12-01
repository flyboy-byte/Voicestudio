// Songs and takes on this device (IndexedDB). Falls back to memory if storage is blocked.
const Store = (() => {
  let db = null;
  const memory = { songs: new Map(), takes: new Map() };

  function open() {
    return new Promise((resolve) => {
      let req;
      try { req = indexedDB.open('voicestudio', 1); } catch (e) { resolve(false); return; }
      req.onupgradeneeded = () => {
        req.result.createObjectStore('songs');
        req.result.createObjectStore('takes');
      };
      req.onsuccess = () => {
        db = req.result;
        // ask the browser not to clear recordings when space runs low
        if (navigator.storage && navigator.storage.persist) navigator.storage.persist().catch(() => {});
        resolve(true);
      };
      req.onerror = () => resolve(false);
    });
  }

  function run(store, mode, fn) {
    return new Promise((resolve, reject) => {
      const tx = db.transaction(store, mode);
      const req = fn(tx.objectStore(store));
      tx.oncomplete = () => resolve(req.result);
      tx.onerror = tx.onabort = () => reject(tx.error);
    });
  }

  const get = (s, k) => (db ? run(s, 'readonly', (o) => o.get(k)) : Promise.resolve(memory[s].get(k)));
  const put = (s, k, v) => (db ? run(s, 'readwrite', (o) => o.put(v, k)) : Promise.resolve(void memory[s].set(k, v)));
  const del = (s, k) => (db ? run(s, 'readwrite', (o) => o.delete(k)) : Promise.resolve(void memory[s].delete(k)));

  return {
    open,
    listSongs: async () => {
      const all = db ? await run('songs', 'readonly', (o) => o.getAll()) : [...memory.songs.values()];
      return all.sort((a, b) => b.updated - a.updated);
    },
    getSong: (id) => get('songs', id),
    putSong: (song) => put('songs', song.id, JSON.parse(JSON.stringify(song))),
    deleteSong: async (song) => {
      for (const t of song.tracks) {
        for (const f of [t.file, t.prev && t.prev.file]) if (f) await del('takes', song.id + '/' + f);
      }
      await del('songs', song.id);
    },
    getTake: (songId, file) => get('takes', songId + '/' + file),
    putTake: (songId, file, rate, data) => put('takes', songId + '/' + file, { rate, data }),
    deleteTake: (songId, file) => del('takes', songId + '/' + file),
  };
})();
