export interface OwnerPage<T> {
  items: T[];
  totalCount: number;
  page: number;
  size: number;
}

export async function collectOwnerPages<T>(
  loadPage: (page: number, size: number) => Promise<OwnerPage<T>>,
  identify: (item: T) => string,
): Promise<{ items: T[]; incomplete: boolean }> {
  const size = 100;
  const items = new Map<string, T>();

  for (let page = 0; page < 20; page += 1) {
    const result = await loadPage(page, size);
    for (const item of result.items) items.set(identify(item), item);
    if (page * size + result.items.length >= result.totalCount || result.items.length < size) {
      return { items: [...items.values()], incomplete: items.size < result.totalCount };
    }
  }

  return { items: [...items.values()], incomplete: true };
}
