// 终端可能禁用站点存储，或仅允许读取。保存失败不应影响当次操作。
export function preference(key) {
  try { return localStorage.getItem(key) } catch { return null }
}
export function remember(key, value) {
  try { localStorage.setItem(key, value) } catch { /* 当前页面仍使用内存中的选择 */ }
}
