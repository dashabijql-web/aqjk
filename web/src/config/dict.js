// 字典：来自《新疆省安监联网数据接入标准 v1.13》附录 B

// 颜色只表示状态：平时整屏是冷色，出问题的地方才变色
export const STATUS = {
  normal: { name: '正常', color: '#22e4ff' },
  fault: { name: '故障', color: '#ff9a2e' },
  alarm: { name: '报警', color: '#ff3d57' },
  offline: { name: '离线', color: '#5d6d86' },
  // 不知道（A6）：这个矿的实时或报警一次都没取到（库连不上、刚开机还在载入）。和"离线"分开：离线是矿上停传、库是通的。
  // 颜色是数据有问题的靛紫（第十二轮 #15，用户 12-11 定），配空心圆环、虚线
  unknown: { name: '数据中断', color: '#959eff' },
}

// 数据滞后、连接中断（A5，第十二轮第 5 题）：冷靛紫，和报警红、故障橙、正常冷青、离线实心灰都分开；配虚线、空心圆环
export const DATA = { color: '#959eff', light: '#c8cdff', border: 'rgba(149, 158, 255, 0.6)', bg: 'rgba(18, 22, 52, 0.9)' }
/** 取状态：认不出的状态当"不知道"，不抛错（第十二轮 #19） */
export const statusOf = (s) => STATUS[s] || STATUS.unknown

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

// 这几种测点报"超限、断电、馈电异常"时不算报警、算故障（用户 12-11 定；后端 Codes.FAULT_SENSOR_TYPES 一样）：
// 分站电源 4002 报超限就是"直流供电"，是设备供电的事。名字写"供电异常"。真接口已经按这个给 level、typeName，演示数据照着算
export const FAULT_SENSOR_TYPES = ['4002']
export const levelOf = (type, sensorType) => {
  const lv = ALARM_TYPES[type]?.level || 'other'
  return lv === 'alarm' && FAULT_SENSOR_TYPES.includes(sensorType) ? 'fault' : lv
}
export const typeNameOf = (type, sensorType) =>
  ALARM_TYPES[type]?.level === 'alarm' && FAULT_SENSOR_TYPES.includes(sensorType) ? '供电异常' :
  type === '001' ? ({ '1001':'局部通风机停', '1002':'风门开', '1003':'风筒无风', '1004':'设备停机', '1008':'有烟雾', '1010':'主通风机停' }[sensorType] || ALARM_TYPES[type].name) :
  ALARM_TYPES[type]?.name || type

// 井下环境甲烷、CO 的报警（超限 001、断电 002、馈电异常 003）才触发全屏的"报警时刻"和声音（计划第 8 项；断电、馈电异常是 12-10 用户定的）；
// 其余报警（局扇停、风筒无风、风门开等）只在地图、名册、实时报警里变色。
// 哪个测点算甲烷 / CO 以后端给的 a.gas 为准（按矿的规则：玉华的 0044 是激光甲烷，别的矿 0044 是氨气；管道里的不算）；
// 没有 gas 字段（旧数据）时才按测点类型猜（GAS_SENSOR）。0044 留着：托管库玉华把激光甲烷填成了 0044，
// 生成离线语音包的 tools/voice/build-list.mjs 靠它把玉华的甲烷测点列进去
export const GAS_SENSOR = { '0001': 'ch4', '0011': 'ch4', '0043': 'ch4', '0044': 'ch4', '0004': 'co' }
/** 'ch4' / 'co' / null */
export const gasOf = (a) => (a.gas !== undefined ? a.gas : GAS_SENSOR[a.sensorType] || null)
export const GAS_TYPES = ['001', '002', '003']
export const isGasAlert = (a) => GAS_TYPES.includes(a.type) && !!gasOf(a)
