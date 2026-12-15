// 所有业务曲线统一的缩放交互：滚轮/触摸缩放，拖拽平移，底部滑块精确选取范围。
export function zoomControls(xAxisIndex = 'all', { slider = true } = {}) {
  const controls = [{
    type: 'inside',
    xAxisIndex,
    filterMode: 'none',
    zoomOnMouseWheel: true,
    moveOnMouseMove: true,
    moveOnMouseWheel: true,
    preventDefaultMouseMove: true,
  }]
  if (slider) controls.push({
    type: 'slider',
    xAxisIndex,
    filterMode: 'none',
    bottom: 6,
    height: 18,
    borderColor: '#285173',
    backgroundColor: 'rgba(12, 37, 65, .72)',
    fillerColor: 'rgba(52, 203, 239, .2)',
    handleSize: '90%',
    handleStyle: { color: '#52dff5', borderColor: '#b7f7ff' },
    dataBackground: { lineStyle: { color: '#46799d' }, areaStyle: { color: '#183a59' } },
    textStyle: { color: '#8fb0d2' },
    showDetail: false,
  })
  return controls
}

export function resetZoom(chart) {
  if (chart && !chart.isDisposed()) chart.dispatchAction({ type: 'dataZoom', start: 0, end: 100 })
}

