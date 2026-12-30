import { describe, expect, it } from 'vitest';
import { consumeSse } from './http';

describe('consumeSse', () => {
  it('parses named events and keeps the incomplete tail', () => {
    const events: Array<{ event: string; data: unknown }> = [];
    const rest = consumeSse(
      'event: item\ndata: {"title":"接口设计"}\n\nevent: done\ndata: {"draftId":"7"}\n\nevent: status\ndata: {"sta',
      {
        onEvent(event, data) {
          events.push({ event, data });
        },
      },
    );
    expect(events).toEqual([
      { event: 'item', data: { title: '接口设计' } },
      { event: 'done', data: { draftId: '7' } },
    ]);
    expect(rest).toContain('event: status');
  });
});
