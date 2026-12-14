import {createServer} from 'node:http';
import fs from 'node:fs/promises';
import path from 'node:path';
import {fileURLToPath,pathToFileURL} from 'node:url';
const source=path.dirname(fileURLToPath(import.meta.url));
const chrome=process.env.CHROME_BIN;
const deps=process.env.DEPS_DIR?path.resolve(process.env.DEPS_DIR):path.join(source,'node_modules');
const fallback=path.join(deps,'puppeteer-core/lib/esm/puppeteer/puppeteer-core.js');
const {default:p}=await import(pathToFileURL(process.env.PUPPETEER_MODULE||fallback));
const out=path.resolve(process.argv[2]||'frames'),mode=process.argv[3]||'all';
await fs.mkdir(out,{recursive:true});
const server=createServer(async(req,res)=>{
 const pathname=new URL(req.url,'http://127.0.0.1').pathname;
 const isDep=pathname.startsWith('/deps/');
 const dir=isDep?deps:source;
 const f=path.resolve(dir,isDep?pathname.slice(6):'.'+pathname);
 if(!f.startsWith(dir+path.sep)){res.writeHead(403).end();return;}
 try{const b=await fs.readFile(f);res.writeHead(200,{'Content-Type':f.endsWith('.html')?'text/html':'text/javascript'}).end(b)}catch{res.writeHead(404).end();}
});
await new Promise(r=>server.listen(0,'127.0.0.1',r));
const browser=await p.launch({executablePath:chrome,headless:true,pipe:true,defaultViewport:{width:mode==='qa'?540:1080,height:mode==='qa'?960:1920},args:['--no-sandbox','--disable-dev-shm-usage','--use-gl=angle','--use-angle=swiftshader','--enable-unsafe-swiftshader']});
try{
 const page=await browser.newPage();page.on('pageerror',e=>console.error(e));
 await page.goto('http://127.0.0.1:'+server.address().port+'/index.html');
 await page.waitForFunction(()=>window.ready===true,{timeout:18000});
 const ids=mode==='qa'?[7,26,53,81,110,119]:Array.from({length:120},(_,i)=>i);
 for(const i of ids){
  await page.evaluate(t=>window.frame(t),i/15);
  await page.screenshot({path:path.join(out,String(i).padStart(3,'0')+'.jpg'),type:'jpeg',quality:95,captureBeyondViewport:false});
  if(i%30===0)console.log('frame',i)
 }
}finally{await browser.close();server.close()}
