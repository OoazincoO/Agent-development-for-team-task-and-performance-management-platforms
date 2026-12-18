import pluginVue from 'eslint-plugin-vue';
import { defineConfigWithVueTs, vueTsConfigs } from '@vue/eslint-config-typescript';
import skipFormatting from '@vue/eslint-config-prettier/skip-formatting';

export default defineConfigWithVueTs(
  {
    name: 'app/files-to-lint',
    files: ['**/*.{ts,mts,vue}'],
  },
  {
    name: 'app/files-to-ignore',
    ignores: ['dist/**', 'node_modules/**', 'coverage/**'],
  },
  pluginVue.configs['flat/recommended'],
  vueTsConfigs.recommended,
  skipFormatting,
  {
    name: 'app/security-and-style',
    rules: {
      'vue/no-v-html': 'error',
      'no-restricted-syntax': [
        'error',
        {
          selector: 'MemberExpression[object.name="localStorage"]',
          message: '不要使用 localStorage。访问令牌只放内存。',
        },
        {
          selector: 'MemberExpression[object.name="sessionStorage"]',
          message: '不要使用 sessionStorage 保存登录态。',
        },
        {
          selector:
            'AssignmentExpression[left.object.name="document"][left.property.name="cookie"]',
          message: '不要写入 document.cookie。刷新令牌只能由服务端通过 Set-Cookie 下发。',
        },
      ],
    },
  },
  {
    files: ['src/App.vue'],
    rules: {
      'vue/multi-word-component-names': 'off',
    },
  },
);
