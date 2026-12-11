// 展示的 11 个矿（芦家窑已停产，2026-12-07 起不展示）。编码和库对应关系来自 2026-12-07 只读查库。
// region = 页面上归哪个片区；db = 数据在哪个库（xj = 新疆库 10.208.128.4，sg = 陕甘库 10.11.100.64，tg = 托管矿井库 10.11.100.60）。
// 两者不一定相同：张双楼的数据在陕甘库，但矿在徐州，归徐州片区（2026-12-09 领导指出）。
// lon/lat 是地图上画点的位置，不是精确坐标；同一县里的几个矿故意错开一点，免得标签叠在一起。
// located: true  = 按公开资料或行政区划码能对上的位置
//          false = 查不到，先放占位，待确认

export const REGIONS = {
  xj: { name: '新疆片区', short: '新疆' },
  sg: { name: '陕甘片区', short: '陕甘' },
  xz: { name: '徐州片区', short: '徐州' }, // 2026-12-09 领导：张双楼不在陕甘
  tg: { name: '托管矿井', short: '托管' },
}

// 飞线汇聚点：徐州集团调度中心（2026-12-07 确认）
// callout：标签挪开多少像素（相对默认位置），用细引线连回点位。徐州一带点挤、飞线又都汇在这里，标签放到东边海面上
export const HQ = { name: '集团调度中心', lon: 117.18, lat: 34.26, located: true, callout: [34, 30] }

// 12-10 用户改名：哈密 → 哈密能源、赛尔红山 → 红山能源（全名没变）；语音包按旧名生成，念法见 utils/voiceText.js 的 SPOKEN
export const MINES = [
  // 新疆片区（新疆库）
  { code: '652201028630', name: '哈密能源', fullName: '徐矿集团哈密能源有限公司', region: 'xj', db: 'xj', lon: 93.4, lat: 42.6, label: 'right', located: true },
  { code: '652923021494', name: '天山俄矿', fullName: '俄霍布拉克煤矿', region: 'xj', db: 'xj', lon: 83.6, lat: 42.4, label: 'right', located: true },
  { code: '652923021507', name: '夏阔坦', fullName: '榆树田煤矿', region: 'xj', db: 'xj', lon: 82.0, lat: 41.4, label: 'bottom', located: true },
  { code: '654226009814', name: '赛尔六矿', fullName: '赛尔能源六矿', region: 'xj', db: 'xj', lon: 85.0, lat: 46.9, label: 'top', located: true }, // 标签不能朝左：会伸进左翼（左侧暗幕 12-07 收窄后露出来了）
  { code: '654226019550', name: '红山能源', fullName: '赛尔能源红山煤矿', region: 'xj', db: 'xj', lon: 86.8, lat: 46.0, label: 'right', located: true },
  // 陕甘片区（陕甘库）
  { code: '610301006605', name: '郭家河', fullName: '陕西郭家河煤业有限责任公司', region: 'sg', db: 'sg', lon: 107.7, lat: 34.6, label: 'bottom', located: true },
  { code: '620823009201', name: '新安', fullName: '新安煤矿', region: 'sg', db: 'sg', lon: 105.9, lat: 35.5, label: 'left', located: true },
  { code: '620823009202', name: '百贯沟', fullName: '百贯沟煤矿', region: 'sg', db: 'sg', lon: 107.2, lat: 36.4, label: 'top', located: true },
  // 徐州片区（数据在陕甘库）
  { code: '620823009203', name: '张双楼', fullName: '张双楼煤矿', region: 'xz', db: 'sg', lon: 116.75, lat: 34.95, label: 'right', callout: [40, -26], located: true }, // 在徐州（2026-12-07 确认）；矿井编码是甘肃崇信的
  // 托管矿井（托管库）
  { code: '110201801000', name: '森泰', fullName: '森泰煤业', region: 'tg', db: 'tg', lon: 112.2, lat: 39.6, label: 'right', located: true },
  { code: '141026014453', name: '玉华', fullName: '玉华煤矿', region: 'tg', db: 'tg', lon: 112.2, lat: 36.1, label: 'right', located: true },
]

// 超过这么久没收到数据，算离线（秒）
export const OFFLINE_SECONDS = 600 // 和后端 aqjk.rules.mine-offline-minutes 一样（10 分钟）
