// 字典：来自《新疆省安监联网数据接入标准 v1.13》附录 B

// 颜色只表示状态：平时整屏是冷色，出问题的地方才变色
export const STATUS = {
  normal: { name: '正常', color: '#22e4ff' },
  fault: { name: '故障', color: '#ff9a2e' },
  alarm: { name: '报警', color: '#ff3d57' },
  offline: { name: '离线', color: '#5d6d86' },
}

// B.3 测点报警/异常类型。level 决定颜色：alarm 红、fault 橙、warn 黄、info 蓝
export const ALARM_TYPES = {
  '001': { name: '超限', level: 'alarm' },
  '002': { name: '断电', level: 'alarm' },
  '003': { name: '馈电异常', level: 'alarm' },
  '004': { name: '断线', level: 'fault' },
  '005': { name: '基站断电', level: 'fault' },
  '006': { name: '基站不通', level: 'fault' },
  '007': { name: '标校', level: 'info' },
  '008': { name: '超量程', level: 'fault' },
  '009': { name: '超上限预警', level: 'warn' },
  '010': { name: '超下限预警', level: 'warn' },
}

export const LEVEL_COLOR = {
  alarm: '#ff3d57',
  fault: '#ff9a2e',
  warn: '#ffd23f',
  info: '#4da3ff',
}

// 首页关键气体：报警值取常见设定，单矿页以各测点自己的报警值为准
export const GAS = {
  ch4: { name: '甲烷', unit: '%', alarm: 1.0, digits: 2 },
  co: { name: '一氧化碳', unit: 'ppm', alarm: 24, digits: 0 },
}

// 只有甲烷、CO 超限才触发全屏的"报警时刻"（计划第 8 项）；其余报警（局扇停、风筒无风、风门开等）只在地图、名册、实时报警里变色。
// 只认井下环境测点：甲烷 0001/0011/0043（托管库玉华把激光甲烷填成了 0044），CO 0004；抽采管道里的甲烷、CO（0022、0038）不算
export const GAS_SENSOR = { '0001': 'ch4', '0011': 'ch4', '0043': 'ch4', '0044': 'ch4', '0004': 'co' }
export const isGasOver = (a) => a.type === '001' && !!GAS_SENSOR[a.sensorType]
