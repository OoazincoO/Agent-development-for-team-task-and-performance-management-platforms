export function safeInternalPath(value: unknown): string {
  if (typeof value !== 'string') return '/board';
  if (!value.startsWith('/') || value.startsWith('//') || value.startsWith('/login'))
    return '/board';
  return value;
}
