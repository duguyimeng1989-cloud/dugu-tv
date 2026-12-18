import { mkdirSync, writeFileSync } from 'node:fs'
import { join } from 'node:path'
import { app } from 'electron'
import type { ConfigSource, SourcePresetInfo } from '@shared/types'
import { addSource, listSources, syncSource } from './sources'
import { readStore, writeStore } from './store'

/** 记住「内置订阅已经送过了」，避免用户删光后重启又冒出来 */
const BUNDLED_FLAG = 'bundled-sources'

/**
 * 内置推荐订阅。
 *
 * 打包版走 `ensureBundledSources()`：装完直接就是「带源」状态，打开就能搜。
 * 设置页里仍然把它列出来，用户可以随时删掉，删干净了也不会自己长回来。
 *
 * 点「添加」时会把配置内容落到 <数据目录>/presets/<id>.json，
 * 而不是引用仓库里的 samples/，这样仓库删了、应用换台机器也能继续用。
 */
export interface SourcePreset {
  id: string
  name: string
  desc: string
  /** 给界面显示用：这个订阅里有几个站点 */
  siteCount: number
  /** 给界面显示用：这个订阅里有几个直播源 */
  liveCount: number
  config: {
    format: string
    name: string
    note: string
    sites: Record<string, unknown>[]
    lives: Record<string, unknown>[]
    tvboxDesktop?: Record<string, unknown>
  }
}

const PUBLIC_CMS: SourcePreset = {
  id: 'public-cms',
  name: '公开可用源（苹果CMS 采集站）',
  desc: '10 个公开采集接口 + 1 个公开直播源。这类源可能失效，失效后可在「影视源」「电视直播」页检测。',
  siteCount: 10,
  liveCount: 1,
  config: {
    format: 'tvbox-desktop/1',
    name: '公开可用源（苹果CMS 采集站）',
    note: '电脑与电视共用的苹果 CMS 点播站和 IPv4 直播清单。新增站点使用各站的 M3U8 线路。',
    sites: [
      {
        key: 'ffzy',
        name: '非凡资源',
        type: 'cms',
        api: 'https://api.ffzyapi.com/api.php/provide/vod',
        searchable: 1
      },
      {
        key: 'lzi',
        name: '量子资源',
        type: 'cms',
        api: 'https://cj.lziapi.com/api.php/provide/vod',
        searchable: 1
      },
      {
        key: 'dyttzy',
        name: '电影天堂资源',
        type: 'cms',
        api: 'https://caiji.dyttzyapi.com/api.php/provide/vod',
        searchable: 1
      },
      {
        key: 'guangsu',
        name: '光速资源',
        type: 'cms',
        api: 'https://api.guangsuapi.com/api.php/provide/vod',
        searchable: 1
      },
      {
        key: 'subo',
        name: '素博资源',
        type: 'cms',
        api: 'https://subocaiji.com/api.php/provide/vod',
        searchable: 1
      },
      {
        key: 'bfzy',
        name: '暴风资源',
        type: 'cms',
        api: 'https://apibfzy.com/api.php/provide/vod/from/bfzym3u8/',
        searchable: 1
      },
      {
        key: 'uku',
        name: 'U酷资源',
        type: 'cms',
        api: 'https://api.ukuapi88.com/api.php/provide/vod/from/ukm3u8/',
        searchable: 1
      },
      {
        key: 'hnzy',
        name: '红牛资源',
        type: 'cms',
        api: 'https://www.hongniuzy2.com/api.php/provide/vod/from/hnm3u8/',
        searchable: 1
      },
      {
        key: 'jyzy',
        name: '金鹰资源',
        type: 'cms',
        api: 'https://jinyingzy.com/api.php/provide/vod/from/jinyingm3u8/',
        searchable: 1
      },
      {
        key: 'hhzy',
        name: '豪华资源',
        type: 'cms',
        api: 'https://hhzyapi.com/api.php/provide/vod/from/hhm3u8/',
        searchable: 1
      }
    ],
    lives: [
      {
        name: '公开直播源·IPv4（txt）',
        type: 0,
        url: 'https://live.zbds.top/tv/iptv4.txt'
      }
    ],
    // 首页内容位沿用电脑版和电视版共同使用的分类配置。
    tvboxDesktop: {
      home: {
        sections: [
          { title: '电影 · 最近更新', site: 'dyttzy' },
          { title: '电影 · 动作片', site: 'ffzy', typeId: 6 },
          { title: '电视剧 · 国产剧', site: 'lzi', typeId: 13 },
          { title: '动漫 · 日本', site: 'guangsu', typeId: 42 },
          { title: '综艺 · 最近更新', site: 'subo' },
          { title: '纪录片', site: 'bfzy', typeId: 28 },
          { title: '电影 · 喜剧片', site: 'uku', typeId: 7 },
          { title: '电影 · 悬疑片', site: 'hhzy', typeId: 35 }
        ]
      }
    }
  }
}

export const SOURCE_PRESETS: SourcePreset[] = [PUBLIC_CMS]

export function listPresets(): SourcePresetInfo[] {
  return SOURCE_PRESETS.map(({ id, name, desc, siteCount, liveCount }) => ({
    id,
    name,
    desc,
    siteCount,
    liveCount
  }))
}

/** 把预设落成数据目录里的一个本地配置文件，再注册成配置源 */
export async function addPreset(id: string): Promise<ConfigSource> {
  const preset = SOURCE_PRESETS.find((p) => p.id === id)
  if (!preset) throw new Error('没有这个内置订阅')

  const dir = join(app.getPath('userData'), 'presets')
  mkdirSync(dir, { recursive: true })
  const file = join(dir, `${preset.id}.json`)
  writeFileSync(file, JSON.stringify(preset.config, null, 2), 'utf8')

  const existing = await listSources()
  const already = existing.find((s) => s.url === file)
  if (already) throw new Error('这个内置订阅已经添加过了')
  return addSource({ name: preset.name, url: file, kind: 'file' })
}

/**
 * 首启把内置订阅装好，让打包版「装完即用」。
 *
 * 只在一个配置源都没有的时候执行 —— 用户自己删光了就不该再冒出来。
 * 装上之后立刻同步一次，这样首屏的「影视源」和「电视直播」就有数据，
 * 不用等用户手动点「同步配置」。
 *
 * 只带**订阅源**，不带设置：API Key、外部播放器路径、收藏与观看历史
 * 都属于使用者的个人数据，绝不能跟着安装包发出去。
 *
 * 用一个标志位记住「已经送过了」：用户之后自己把源删光、重启，不会又长回来。
 */
export async function ensureBundledSources(): Promise<boolean> {
  if (SOURCE_PRESETS.length === 0) return false
  if (await readStore<boolean>(BUNDLED_FLAG, false)) return false
  const existing = await listSources()
  if (existing.length) {
    await writeStore(BUNDLED_FLAG, true)
    return false
  }
  try {
    const source = await addPreset(SOURCE_PRESETS[0].id)
    await writeStore(BUNDLED_FLAG, true)
    await syncSource(source.id)
    return true
  } catch (err) {
    // 写不进去就退回首启引导页，用户仍然可以手动添加
    console.error('[presets] 首启写入内置订阅失败：', err)
    return false
  }
}

