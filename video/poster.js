// The picture in the README that opens the video: node poster.js FILE (in video/build)
const { chromium } = require('playwright')
const { execFileSync } = require('child_process')
const fs = require('fs')
;(async () => {
  execFileSync('ffmpeg', ['-loglevel', 'error', '-y', '-ss', '12.4', '-i', 'pocketdev-en.mp4', '-frames:v', '1', 'poster-frame.png'])
  const frame = fs.readFileSync('poster-frame.png').toString('base64')
  const browser = await chromium.launch()
  const page = await browser.newPage({ viewport: { width: 1080, height: 1200 } })
  await page.setContent(`<style>body{margin:0;background:url(data:image/png;base64,${frame}) 0 -415px;height:1200px}
    div{position:absolute;left:50%;bottom:26px;transform:translateX(-50%);display:flex;gap:26px;align-items:center;white-space:nowrap;
    background:#74d8e2;color:#06222a;font:600 46px Inter,sans-serif;padding:26px 52px 26px 44px;border-radius:70px}</style>
    <div><svg width="40" height="46"><path d="M3 3L37 23L3 43Z" fill="#06222a" stroke="#06222a" stroke-width="5" stroke-linejoin="round"/></svg>Watch the video · 80 s</div>`)
  await page.screenshot({ path: 'poster.png' })
  await browser.close()
  execFileSync('ffmpeg', ['-loglevel', 'error', '-y', '-i', 'poster.png', '-c:v', 'libwebp', '-quality', '85', process.argv[2]])
})()
