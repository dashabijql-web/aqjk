import js from '@eslint/js'
import vue from 'eslint-plugin-vue'
import globals from 'globals'

export default [
  js.configs.recommended,
  ...vue.configs['flat/essential'],
  { files: ['src/**/*.{js,vue}'], languageOptions: { globals: globals.browser } },
  { files: ['src/Home.vue'], rules: { 'vue/multi-word-component-names': 'off' } },
  // 这两个模板的中文文案用全角空格排版。
  { files: ['src/views/LoginView.vue', 'src/components/a/TopBar.vue'], rules: { 'no-irregular-whitespace': 'off' } },
  { files: ['tests/**/*.js', '*.config.js'], languageOptions: { globals: globals.node } },
]
