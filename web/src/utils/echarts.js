import * as echarts from 'echarts'
import { onMounted, onBeforeUnmount, watch, inject } from 'vue'

export { echarts }

// 图表统一用这个：挂载时初始化，数据变了重画，卸载时销毁。
// 画布按 1920×1080 画，再整体缩放；大屏分辨率高时提高像素比，避免发虚。
export function useChart(elRef, buildOption, source, onReady) {
  let chart = null
  const scale = inject('screenScale', { value: 1 })
  onMounted(() => {
    const dpr = Math.min(3, (window.devicePixelRatio || 1) * Math.max(1, scale.value || 1))
    chart = echarts.init(elRef.value, null, { devicePixelRatio: dpr })
    chart.setOption(buildOption(), true)
    onReady && onReady(chart)
  })
  if (source) watch(source, () => chart && chart.setOption(buildOption()), { deep: true })
  onBeforeUnmount(() => chart && chart.dispose())
  // 从头再画一遍（带 ECharts 自己的出场动画）：入场动画（⑥）时图表挂载那一遍是在看不见的时候画的
  const replay = () => { if (chart) { chart.clear(); chart.setOption(buildOption(), true) } }
  return { getChart: () => chart, replay }
}

// 深色玻璃风格的提示框
export const tooltipStyle = {
  backgroundColor: 'rgba(4, 22, 48, 0.92)',
  borderColor: 'rgba(34, 228, 255, 0.45)',
  borderWidth: 1,
  padding: [8, 12],
  textStyle: { color: '#d8ecff', fontSize: 14 },
  extraCssText: 'box-shadow: 0 0 18px rgba(34,228,255,.25); border-radius: 2px;',
}

export const axisCommon = {
  axisLine: { lineStyle: { color: 'rgba(120, 170, 230, 0.35)' } },
  axisTick: { show: false },
  axisLabel: { color: '#8aa6c8', fontSize: 13 },
  splitLine: { lineStyle: { color: 'rgba(120, 170, 230, 0.12)', type: 'dashed' } },
}
