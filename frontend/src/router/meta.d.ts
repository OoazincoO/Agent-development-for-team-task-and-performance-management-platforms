export {};

declare module 'vue-router' {
  interface RouteMeta {
    public?: boolean;
    title?: string;
    platformAdmin?: boolean;
  }
}
