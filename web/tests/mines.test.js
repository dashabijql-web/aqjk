import { readFileSync } from 'node:fs'
import { parse } from 'yaml'
import { expect, test } from 'vitest'
import { MINES, REGIONS, OFFLINE_SECONDS } from '../src/config/mines'

const file = new URL('../../server/src/main/resources/application.yml', import.meta.url)
const { aqjk } = parse(readFileSync(file, 'utf8'))

test('11 座矿的编码、名称、展示片区和数据来源与后端一致', () => {
  expect(MINES).toHaveLength(11)
  expect(new Set(MINES.map(m => m.code)).size).toBe(11)
  const mines = MINES.map(({ code, name, fullName, region, db }) => ({ code, name, 'full-name': fullName, region, db }))
  expect(mines).toEqual(aqjk.mines)
  for (const m of mines) {
    expect(Object.hasOwn(REGIONS, m.region)).toBe(true)
    expect(Object.hasOwn(aqjk.dbs, m.db)).toBe(true)
  }
  expect(mines.find(m => m.name === '张双楼')).toMatchObject({ region: 'xz', db: 'sg' })
})

test('片区顺序、全名和简称与后端一致', () => {
  const regions = Object.entries(REGIONS).map(([key, r]) => ({ key, name: r.name, 'short-name': r.short }))
  expect(regions).toEqual(aqjk.regions)
})

test('矿井离线时间与后端一致', () => {
  expect(OFFLINE_SECONDS).toBe(aqjk.rules['mine-offline-minutes'] * 60)
})
