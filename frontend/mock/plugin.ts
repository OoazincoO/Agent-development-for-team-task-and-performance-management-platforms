import type { IncomingMessage, ServerResponse } from 'node:http';
import type { Plugin } from 'vite';
import { handleMockRequest } from './routes.ts';

function mockMiddleware(
  req: IncomingMessage,
  res: ServerResponse,
  next: (err?: unknown) => void,
): void {
  void handleMockRequest(req, res)
    .then((handled) => {
      if (!handled) next();
    })
    .catch(() => {
      if (res.headersSent || res.writableEnded) return;
      res.statusCode = 500;
      res.setHeader('Content-Type', 'application/json; charset=utf-8');
      res.end(
        JSON.stringify({
          code: 'INTERNAL',
          message: 'mock 服务异常',
          traceId: 'mock',
          details: [],
        }),
      );
    });
}

export function mockApiPlugin(): Plugin {
  return {
    name: 'teamtask-mock-api',
    configureServer(server) {
      server.middlewares.use(mockMiddleware);
    },
    configurePreviewServer(server) {
      server.middlewares.use(mockMiddleware);
    },
  };
}
