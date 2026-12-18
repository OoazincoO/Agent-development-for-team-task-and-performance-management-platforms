<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import type { ReasonKind } from '@/composables/useKanbanDrag';
import { CLOSE_REASONS } from '@/constants/task';

const props = defineProps<{ modelValue: boolean; kind: ReasonKind }>();
const emit = defineEmits<{
  'update:modelValue': [value: boolean];
  confirm: [value: string];
  cancel: [];
}>();

const text = ref('');
const closeReason = ref('');
const error = ref('');
const confirmed = ref(false);
const title = computed(() => {
  if (props.kind === 'reject') return '填写驳回原因';
  if (props.kind === 'reopen') return '填写重新打开原因';
  return '选择关闭原因';
});

watch(
  () => props.modelValue,
  (visible) => {
    if (!visible) return;
    text.value = '';
    closeReason.value = '';
    error.value = '';
    confirmed.value = false;
  },
);

function submit() {
  if (props.kind === 'close') {
    if (!closeReason.value) {
      error.value = '请选择关闭原因';
      return;
    }
    confirmed.value = true;
    emit('confirm', closeReason.value);
    emit('update:modelValue', false);
    return;
  }
  const value = text.value.trim();
  if (!value) {
    error.value = '请填写原因';
    return;
  }
  confirmed.value = true;
  emit('confirm', value);
  emit('update:modelValue', false);
}

function onClosed() {
  if (!confirmed.value) emit('cancel');
}
</script>

<template>
  <el-dialog
    :model-value="props.modelValue"
    :title="title"
    width="420px"
    append-to-body
    @update:model-value="emit('update:modelValue', $event)"
    @closed="onClosed"
  >
    <p class="hint">提交后才会请求状态变更。取消则卡片回到原列。</p>
    <el-select
      v-if="props.kind === 'close'"
      v-model="closeReason"
      placeholder="选择关闭原因"
      style="width: 100%"
    >
      <el-option
        v-for="item in CLOSE_REASONS"
        :key="item.value"
        :label="item.label"
        :value="item.value"
      />
    </el-select>
    <el-input
      v-else
      v-model="text"
      type="textarea"
      :rows="3"
      maxlength="200"
      show-word-limit
      placeholder="请填写原因"
    />
    <p v-if="error" class="error">{{ error }}</p>
    <template #footer>
      <el-button @click="emit('update:modelValue', false)">取消</el-button>
      <el-button type="primary" @click="submit">提交</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.hint {
  margin: 0 0 12px;
  color: #667085;
  font-size: 13px;
}
.error {
  margin: 8px 0 0;
  color: #b42318;
  font-size: 13px;
}
</style>
