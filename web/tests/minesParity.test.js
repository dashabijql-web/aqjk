import { describe, it, expect } from 'vitest'
import fs from 'node:fs'
import path from 'node:path'
import YAML from 'yaml'
import { MINES, REGIONS, OFFLINE_SECONDS } from '../src/config/mines.js'

describe('前后端矿井与片区配置一致性（mines.js vs application.yml）', () => {
  const ymlPath = path.resolve(import.meta.dirname, '../../server/src/main/resources/application.yml')
  const config = YAML.parse(fs.readFileSync(ymlPath, 'utf8'))
  const backendMines = config.aqjk.mines
  const backendRegions = config.aqjk.regions

  it('11 座矿的编码、名称、全名、片区和所属库完全一致', () => {
    expect(MINES).toHaveLength(11)
    expect(backendMines).toHaveLength(11)

    const feList = MINES.map((m) => ({
      code: m.code,
      name: m.name,
      fullName: m.fullName,
      region: m.region,
      db: m.db,
    }))
    const beList = backendMines.map((m) => ({
      code: String(m.code),
      name: m.name,
      fullName: m['full-name'],
      region: m.region,
      db: m.db,
    }))
    expect(feList).toEqual(beList)
  })

  it('4 个片区的键名、全称、简称及顺序完全一致', () => {
    const feRegions = Object.entries(REGIONS).map(([key, r]) => ({
      key,
      name: r.name,
      short: r.short,
    }))
    const beRegions = backendRegions.map((r) => ({
      key: r.key,
      name: r.name,
      short: r['short-name'],
    }))
    expect(feRegions).toEqual(beRegions)
  })

  it('离线判定窗口与后端规则一致', () => {
    expect(OFFLINE_SECONDS).toBe(config.aqjk.rules['mine-offline-minutes'] * 60)
  })
})
