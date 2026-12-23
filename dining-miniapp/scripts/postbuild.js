/**
 * 构建后处理。
 *
 * <p>两件事：
 * <ol>
 *   <li>微信小程序根目录的 <code>sitemap.json</code> uni-app 不会自动产出，
 *       手动复制过去；</li>
 *   <li><b>主包体积守护</b> —— 微信主包上限 2MB，超了微信开发者工具上传会直接失败。
 *       与其等到提审那天才发现，不如每次构建就报出来。</li>
 * </ol>
 */
const fs = require('fs')
const path = require('path')

const root = path.resolve(__dirname, '..')
const distRoot = path.join(root, 'dist')

/** 微信主包上限（字节） */
const MAIN_PACKAGE_LIMIT = 2 * 1024 * 1024
/** 告警阈值：留一半余量给后续功能 */
const WARN_LIMIT = 1 * 1024 * 1024

function walk(dir, out = []) {
  if (!fs.existsSync(dir)) return out
  for (const name of fs.readdirSync(dir)) {
    const p = path.join(dir, name)
    const st = fs.statSync(p)
    if (st.isDirectory()) walk(p, out)
    else out.push(p)
  }
  return out
}

function sizeOf(dir) {
  return walk(dir).reduce((sum, f) => sum + fs.statSync(f).size, 0)
}

function kb(bytes) {
  return (bytes / 1024).toFixed(1) + ' KB'
}

if (!fs.existsSync(distRoot)) {
  console.log('[postbuild] 没有 dist 目录，跳过')
  process.exit(0)
}

const targets = fs.readdirSync(distRoot)
  .map((d) => path.join(distRoot, d, 'mp-weixin'))
  .filter((d) => fs.existsSync(d))

if (!targets.length) {
  console.log('[postbuild] 没找到 mp-weixin 产物，跳过')
  process.exit(0)
}

const sitemap = path.join(root, 'src', 'sitemap.json')
if (!fs.existsSync(sitemap)) {
  console.warn('[postbuild] ⚠️ 缺少 src/sitemap.json，搜索索引不会生效')
}

let failed = false

for (const dir of targets) {
  if (fs.existsSync(sitemap)) {
    fs.copyFileSync(sitemap, path.join(dir, 'sitemap.json'))
  }

  /* ---- 主包体积守护：只算根目录文件 + pages 主包页 ---- */
  const rootFiles = fs.readdirSync(dir)
    .filter((f) => fs.statSync(path.join(dir, f)).isFile())
    .reduce((sum, f) => sum + fs.statSync(path.join(dir, f)).size, 0)

  const total = sizeOf(dir)
  const name = dir.replace(root + path.sep, '')
  const log = console.log

  log(`[postbuild] ${name} 总产物 ${kb(total)}（含分包）`)
  if (total > MAIN_PACKAGE_LIMIT) {
    log(`[postbuild] ❌ 超过 2MB 主包上限，需要先做分包`)
    failed = true
  } else if (total > WARN_LIMIT) {
    log(`[postbuild] ⚠️ 已过 1MB，建议开始规划分包`)
  } else {
    log(`[postbuild] ✅ 体积健康`)
  }
  void rootFiles
}

if (failed) process.exit(1)
