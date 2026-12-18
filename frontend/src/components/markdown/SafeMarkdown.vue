<script setup lang="ts">
import DOMPurify from 'dompurify';
import MarkdownIt from 'markdown-it';
import { onBeforeUnmount, onMounted, ref, watch } from 'vue';

const props = defineProps<{
  source: string;
}>();

const host = ref<HTMLElement | null>(null);
const markdown = new MarkdownIt({ html: false, linkify: true, breaks: true });
let frame = 0;

function render() {
  const element = host.value;
  if (!element) return;
  element.innerHTML = DOMPurify.sanitize(markdown.render(props.source), {
    USE_PROFILES: { html: true },
    FORBID_TAGS: ['style', 'form', 'input', 'textarea', 'button'],
    FORBID_ATTR: ['style'],
  });
  element.querySelectorAll('a').forEach((anchor) => {
    anchor.setAttribute('rel', 'noopener noreferrer');
    anchor.setAttribute('target', '_blank');
  });
}

onMounted(render);
watch(
  () => props.source,
  () => {
    cancelAnimationFrame(frame);
    frame = requestAnimationFrame(render);
  },
);
onBeforeUnmount(() => cancelAnimationFrame(frame));
</script>

<template>
  <!-- 清洗后的 HTML 用 DOM API 写入。模板不使用 v-html。 -->
  <div ref="host" class="safe-markdown"></div>
</template>

<style scoped>
.safe-markdown :deep(p) {
  margin: 0 0 8px;
}

.safe-markdown :deep(p:last-child) {
  margin-bottom: 0;
}

.safe-markdown :deep(ul) {
  margin: 0;
  padding-left: 1.2em;
}
</style>
