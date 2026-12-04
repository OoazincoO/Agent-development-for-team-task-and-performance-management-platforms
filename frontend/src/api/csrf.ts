export function readCsrfToken(): string {
  const matched = document.cookie.match(/(?:^|; )csrf_token=([^;]*)/);
  return matched?.[1] ? decodeURIComponent(matched[1]) : '';
}
