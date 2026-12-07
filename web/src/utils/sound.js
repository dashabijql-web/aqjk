// 报警提示音：用 WebAudio 现场合成两声短促的“嘀嘀”，不依赖音频文件，内网也能用
let ctx
export function beep() {
  try {
    ctx = ctx || new (window.AudioContext || window.webkitAudioContext)()
    const t0 = ctx.currentTime
    for (let i = 0; i < 2; i++) {
      const osc = ctx.createOscillator()
      const gain = ctx.createGain()
      osc.type = 'square'
      osc.frequency.value = 880
      gain.gain.setValueAtTime(0.0001, t0 + i * 0.28)
      gain.gain.exponentialRampToValueAtTime(0.25, t0 + i * 0.28 + 0.02)
      gain.gain.exponentialRampToValueAtTime(0.0001, t0 + i * 0.28 + 0.2)
      osc.connect(gain).connect(ctx.destination)
      osc.start(t0 + i * 0.28)
      osc.stop(t0 + i * 0.28 + 0.22)
    }
  } catch (e) {
    console.warn('提示音播放失败', e)
  }
}
