// In video/build: node ../film.js still 3.5 20 (pictures of these seconds) or node ../film.js part 0 3 30 (first of three parts)
const {chromium}=require('playwright'),fs=require('fs'),{spawn}=require('child_process')
;(async()=>{const [mode,...a]=process.argv.slice(2);const marks=JSON.parse(fs.readFileSync('audio/marks.json'));
const places={};for(const f of fs.readdirSync('shots'))if(f.endsWith('.txt'))places[f.slice(0,-4)]=fs.readFileSync('shots/'+f,'utf8').trim().split(' ').map(Number)
fs.writeFileSync(`film-${process.pid}.html`,fs.readFileSync('../film.html','utf8').replace('MARKS',JSON.stringify(marks)).replace('PLACES',JSON.stringify(places)))
const b=await chromium.launch();const p=await b.newPage({viewport:{width:1080,height:1920}});p.on('pageerror',e=>console.log('ERR',e.message));p.on('requestfailed',r=>console.log('MISSING',r.url()))
await p.goto('file://'+process.cwd()+`/film-${process.pid}.html`);await p.waitForLoadState('load');await p.evaluate(async()=>{await document.fonts.ready;await Promise.all([...document.images].map(i=>i.decode().catch(()=>0)));await Promise.all(Object.values(imgs).map(i=>i.decode()));place();window.TAPS=taps.map(x=>x[0])});fs.writeFileSync('audio/taps.json',JSON.stringify(await p.evaluate(()=>TAPS)))
if(mode==='still')fs.mkdirSync('still',{recursive:true});if(mode==='still')for(const t of a){await p.evaluate(t=>render(t),+t);await p.screenshot({path:`still/${String(t).padStart(5,'0')}.jpg`,type:'jpeg',quality:80})}
else{const [i,n,fps]=a.map(Number),N=Math.ceil(marks.at(-1).end*fps),from=Math.floor(N*i/n),to=Math.floor(N*(i+1)/n)
const ff=spawn('ffmpeg',['-loglevel','error','-y','-f','image2pipe','-c:v','mjpeg','-r',fps,'-i','-','-c:v','libx264','-preset','veryfast','-crf','14','-pix_fmt','yuv420p','-threads','1',`part${i}.mp4`],{stdio:['pipe','inherit','inherit']})
for(let f=from;f<to;f++){await p.evaluate(t=>render(t),f/fps);if(!ff.stdin.write(await p.screenshot({type:'jpeg',quality:95})))await new Promise(r=>ff.stdin.once('drain',r))}
ff.stdin.end();await new Promise(r=>ff.on('close',r));console.log('part',i,to-from)}
await b.close();fs.unlinkSync(`film-${process.pid}.html`)})()
