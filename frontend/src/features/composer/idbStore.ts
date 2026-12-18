import type { ProjectFolder, SavedControl } from "./types";

const DB_NAME = "zpdf-form-composer";
const DB_VERSION = 1;
const STORE_FOLDERS = "folders";
const STORE_CONTROLS = "controls";

// 收藏复用控件索引，保留键与项目 UUID 隔离，不创建可重命名或删除的项目。
export const FAVORITES_FOLDER_ID = "@favorites";

let dbPromise: Promise<IDBDatabase> | undefined;

export function createUuid(): string {
  if (typeof crypto !== "undefined" && typeof crypto.randomUUID === "function") {
    return crypto.randomUUID();
  }
  return `id-${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 10)}`;
}

function openDb(): Promise<IDBDatabase> {
  if (dbPromise) return dbPromise;
  dbPromise = new Promise<IDBDatabase>((resolve, reject) => {
    if (typeof indexedDB === "undefined") {
      reject(new Error("当前浏览器不支持 IndexedDB。"));
      return;
    }
    const request = indexedDB.open(DB_NAME, DB_VERSION);
    request.onupgradeneeded = () => {
      const db = request.result;
      if (!db.objectStoreNames.contains(STORE_FOLDERS)) {
        db.createObjectStore(STORE_FOLDERS, { keyPath: "id" });
      }
      if (!db.objectStoreNames.contains(STORE_CONTROLS)) {
        const store = db.createObjectStore(STORE_CONTROLS, { keyPath: "id" });
        store.createIndex("by_folder", "folderId", { unique: false });
      }
    };
    request.onsuccess = () => resolve(request.result);
    request.onerror = () => {
      dbPromise = undefined;
      reject(request.error ?? new Error("无法打开本地 IndexedDB 存储。"));
    };
  });
  return dbPromise;
}

function requestToPromise<T>(req: IDBRequest<T>): Promise<T> {
  return new Promise((resolve, reject) => {
    req.onsuccess = () => resolve(req.result);
    req.onerror = () => reject(req.error ?? new Error("IndexedDB 操作失败。"));
  });
}

function txDone(tx: IDBTransaction): Promise<void> {
  return new Promise((resolve, reject) => {
    tx.oncomplete = () => resolve();
    tx.onerror = () => reject(tx.error ?? new Error("IndexedDB 事务失败。"));
    tx.onabort = () => reject(tx.error ?? new Error("IndexedDB 事务已中止。"));
  });
}

/** 剥离 Vue Proxy 与多余引用，防止 IndexedDB structured clone 报 DataCloneError */
function clonePlain<T>(value: T): T {
  return JSON.parse(JSON.stringify(value)) as T;
}

export async function listFolders(): Promise<ProjectFolder[]> {
  const db = await openDb();
  const tx = db.transaction(STORE_FOLDERS, "readonly");
  const rows = await requestToPromise<ProjectFolder[]>(tx.objectStore(STORE_FOLDERS).getAll());
  return rows.sort((a, b) => a.createdAt - b.createdAt);
}

export async function createFolder(name: string, description?: string): Promise<ProjectFolder> {
  const trimmed = name.trim();
  if (!trimmed) {
    throw new Error("项目文件夹名称不能为空。");
  }
  const now = Date.now();
  const folder: ProjectFolder = {
    id: createUuid(),
    name: trimmed,
    description: description?.trim() || undefined,
    createdAt: now,
    updatedAt: now,
  };
  const db = await openDb();
  const tx = db.transaction(STORE_FOLDERS, "readwrite");
  tx.objectStore(STORE_FOLDERS).put(clonePlain(folder));
  await txDone(tx);
  return folder;
}

export async function updateFolder(
  id: string,
  patch: { name?: string; description?: string },
): Promise<ProjectFolder> {
  const db = await openDb();
  const tx = db.transaction(STORE_FOLDERS, "readwrite");
  const store = tx.objectStore(STORE_FOLDERS);
  const existing = await requestToPromise<ProjectFolder | undefined>(store.get(id));
  if (!existing) {
    throw new Error("目标项目文件夹不存在。");
  }
  const nextName = patch.name !== undefined ? patch.name.trim() : existing.name;
  if (!nextName) {
    throw new Error("项目文件夹名称不能为空。");
  }
  const updated: ProjectFolder = {
    ...existing,
    name: nextName,
    description:
      patch.description !== undefined
        ? patch.description.trim() || undefined
        : existing.description,
    updatedAt: Date.now(),
  };
  store.put(clonePlain(updated));
  await txDone(tx);
  return updated;
}

export async function deleteFolder(id: string): Promise<void> {
  const db = await openDb();
  const tx = db.transaction([STORE_FOLDERS, STORE_CONTROLS], "readwrite");
  const folderStore = tx.objectStore(STORE_FOLDERS);
  const controlStore = tx.objectStore(STORE_CONTROLS);
  const index = controlStore.index("by_folder");

  const keys = await requestToPromise<IDBValidKey[]>(index.getAllKeys(id));
  for (const key of keys) {
    controlStore.delete(key);
  }
  folderStore.delete(id);
  await txDone(tx);
}

export async function listControlsByFolder(folderId: string): Promise<SavedControl[]> {
  const db = await openDb();
  const tx = db.transaction(STORE_CONTROLS, "readonly");
  const index = tx.objectStore(STORE_CONTROLS).index("by_folder");
  const rows = await requestToPromise<SavedControl[]>(index.getAll(folderId));
  return rows.sort((a, b) => a.createdAt - b.createdAt);
}

export async function listControlCountsByFolder(): Promise<Record<string, number>> {
  const db = await openDb();
  const tx = db.transaction(STORE_CONTROLS, "readonly");
  const rows = await requestToPromise<SavedControl[]>(tx.objectStore(STORE_CONTROLS).getAll());
  const counts: Record<string, number> = {};
  for (const row of rows) {
    if (row.folderId === FAVORITES_FOLDER_ID) continue;
    counts[row.folderId] = (counts[row.folderId] ?? 0) + 1;
  }
  return counts;
}

export async function saveControl(
  input: Omit<SavedControl, "id" | "createdAt" | "updatedAt"> & { id?: string; createdAt?: number },
): Promise<SavedControl> {
  const now = Date.now();
  const record: SavedControl = clonePlain({
    ...input,
    id: input.id ?? createUuid(),
    createdAt: input.createdAt ?? now,
    updatedAt: now,
  });
  const db = await openDb();
  const tx = db.transaction(STORE_CONTROLS, "readwrite");
  tx.objectStore(STORE_CONTROLS).put(record);
  await txDone(tx);
  return record;
}

export async function saveControlsBatch(
  inputs: Omit<SavedControl, "id" | "createdAt" | "updatedAt">[],
): Promise<SavedControl[]> {
  if (inputs.length === 0) return [];
  const baseTime = Date.now();
  const records: SavedControl[] = inputs.map((item, idx) =>
    clonePlain({
      ...item,
      id: createUuid(),
      createdAt: baseTime + idx,
      updatedAt: baseTime + idx,
    }),
  );
  const db = await openDb();
  const tx = db.transaction(STORE_CONTROLS, "readwrite");
  const store = tx.objectStore(STORE_CONTROLS);
  for (const record of records) {
    store.put(record);
  }
  await txDone(tx);
  return records;
}

export async function deleteControl(id: string): Promise<void> {
  const db = await openDb();
  const tx = db.transaction(STORE_CONTROLS, "readwrite");
  tx.objectStore(STORE_CONTROLS).delete(id);
  await txDone(tx);
}

export async function clearDatabase(): Promise<void> {
  const db = await openDb();
  const tx = db.transaction([STORE_FOLDERS, STORE_CONTROLS], "readwrite");
  tx.objectStore(STORE_FOLDERS).clear();
  tx.objectStore(STORE_CONTROLS).clear();
  await txDone(tx);
}
