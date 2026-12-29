/* Pure offline regression: real app entry point, controllable local library,
 * paused native snapshot only. No media, account service or native compilation. */
const assert = require('node:assert/strict');
const path = require('node:path');
const {chromium} = require('playwright');
const root = path.join(__dirname,'..','ui');
const track = id => ({id,name:'测试歌曲 '+id,artist:'合成歌手',dt:180000,type:'wy',picUrl:'/cover/'+id});
const a=track('a'), b=track('b'), c=track('c'), d=track('d'), e=track('e');
const ids = rows => rows.map(x=>x.id);
async function until(ready,page){const deadline=Date.now()+10000;while(!ready()){if(Date.now()>deadline)throw Error('Fixture state did not settle');await page.waitForTimeout(30);}}
async function run(browser, kind){
 const context=await browser.newContext({viewport:{width:1280,height:720}});
 const page=await context.newPage(), writes=[],errors=[],gets=[];
 let stored=kind==='fresh'?{favorites:[],playlists:[]}:{favorites:[a,b],playlists:[a,c],recent:[b,c,a],authenticated:kind==='authenticated'};
 let releaseGet,firstGet=new Promise(r=>releaseGet=r),releaseRecovery, recovery=new Promise(r=>releaseRecovery=r);
 await page.addInitScript(({a,b,c})=>{window.fakePlayback={snapshot:{schema:1,track:a,position:20,duration:180,mode:'list',list:[a,c],listSource:'queue'},state:'paused',ready:true,wantPlay:false};window.MingmingNativePlayer={read(){return JSON.stringify(window.fakePlayback)},command(){}};HTMLMediaElement.prototype.play=()=>Promise.reject(Error('No media allowed'));},{a,b,c});
 page.on('pageerror',err=>errors.push(err.message));
 await page.route('**/*',async route=>{
  const url=new URL(route.request().url()), req=route.request();
  if(req.resourceType()==='media'||url.pathname==='/api/music/url'){errors.push('unexpected audio');return route.abort();}
  if(url.origin==='http://music-fixture.test'&&['/','/app.css','/app.js'].includes(url.pathname)){const f=url.pathname==='/'?'index.html':url.pathname.slice(1);return route.fulfill({path:path.join(root,f),contentType:f.endsWith('html')?'text/html':f.endsWith('css')?'text/css':'application/javascript'});}
  if(url.pathname==='/api/library'){
   if(req.method()==='GET'){gets.push(req.method());if(gets.length===1)await firstGet;
    if(kind==='retry'&&gets.length===1)return route.fulfill({status:503,json:{message:'故障'}});
    if(kind==='retry'&&gets.length===2)return route.fulfill({json:{favorites:[],playlists:'invalid'}});
    if(kind==='retry')await recovery;
    return route.fulfill({json:stored});
   }
   const body=JSON.parse(req.postData());writes.push(body);stored={...body,authenticated:kind==='authenticated'};return route.fulfill({json:stored});
  }
  if(url.pathname==='/api/music/search')return route.fulfill({json:{data:[a,b,c,d,e],more:false}});
  if(url.pathname==='/health')return route.fulfill({json:{capabilities:{fixture:true}}});
  if(url.pathname==='/api/netease/catplaylists')return route.fulfill({json:{playlists:[]}});
  if(url.pathname==='/api/netease/catalogue')return route.fulfill({json:{sub:[]}});
  if(url.pathname==='/api/user'||url.pathname==='/api/scan'){errors.push('auth started on unresolved identity baseline');return route.fulfill({status:503,json:{}});}
  if(url.pathname.startsWith('/api/'))return route.fulfill({json:{}});
  if(req.resourceType()==='image')return route.fulfill({contentType:'image/svg+xml',body:'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 10 10"><rect width="10" height="10" fill="green"/></svg>'});
  return route.abort();
 });
 try{
  await page.goto('http://music-fixture.test/');
  await page.waitForFunction(()=>document.getElementById('player-title').textContent.includes('测试歌曲 a'));
  assert.equal(writes.length,0,'paused native restoration before GET cannot replace library');
  if(kind==='retry'){
   // Moderately slow initialization/failure: actions are accepted optimistically
   // but no saved array is replaced until the authoritative GET succeeds.
   await page.locator('[data-page="search"]').click();
   await page.locator('#search-input').fill('test');await page.locator('#search-form').evaluate(el=>el.dispatchEvent(new Event('submit',{cancelable:true})));
   await page.waitForSelector('[data-track-id="d"]');
   const action=async(id,key)=>{const row=page.locator('[data-track-id="'+id+'"]');await row.focus();await row.locator('[data-action="'+key+'"]').click();};
   await action('a','favorite'); // already favorite persisted, retain (do not toggle unseen)
   await action('d','favorite'); // new add
   await action('b','favorite');await action('b','favorite'); // explicit cancellation even though b exists in persisted baseline
   await action('e','queue'); // add then remove before GET -- must not remain
   await action('e','queue');
   await action('a','queue'); // baseline contains a, explicit add must retain a
   await page.locator('[data-page="account"]').click();await page.locator('#account-login').click();
   await page.locator('#auth-form').evaluate(el=>el.dispatchEvent(new Event('submit',{cancelable:true})));assert.match(await page.locator('#auth-message').textContent(),/正在加载本地/);
   await page.keyboard.press('Escape');await page.locator('#account-scan-login').click();assert.match(await page.locator('#scan-message').textContent(),/正在加载本地/);await page.keyboard.press('Escape');
   await page.locator('[data-page="queue"]').click();assert.equal(writes.length,0);
   await page.evaluate(d=>{window.fakePlayback.snapshot.track=d;window.MingmingTVForeground();},d);
   releaseGet();await until(()=>gets.length>=3,page);assert.equal(writes.length,0,'failed and malformed GET cannot trigger PUT');
   releaseRecovery();
  }else releaseGet();
  if(kind!=='retry'){
   await page.waitForTimeout(150);assert.equal(writes.length,0,'cold-start paused restoration must not publish even after GET');
   await page.locator('[data-page="queue"]').click();
   if(kind==='fresh')assert.match(await page.locator('#content').innerText(),/播放列表还是空的/);
   else await page.waitForSelector('#content [data-track-id="c"]');
   assert.deepEqual(errors,[]);console.log('initial library hydration passed without startup writes',kind);return;
  }
  await until(()=>writes.length>0,page);
  assert.equal(writes.length,1);assert.equal(writes[0].merge,undefined,'normal membership writes remain replace semantics');
  assert.deepEqual(ids(writes[0].favorites),['a','d']);assert.deepEqual(ids(writes[0].playlists),['a','c']);assert.deepEqual(ids(writes[0].recent),['d','b','c','a']);
  if(kind==='retry'){
   await page.waitForSelector('#content [data-track-id="c"]');
   await page.locator('[data-page="favorites"]').click();await page.waitForSelector('[data-track-id="d"]');
   const row=page.locator('[data-track-id="d"]');await row.focus();await row.locator('[data-action="remove-favorite"]').click();
   await until(()=>writes.length>=2,page);assert.deepEqual(ids(writes[1].favorites),['a'],'explicit removal after hydration persists without merge');
  }
  assert.deepEqual(errors,[]);console.log('initial library hydration passed',kind,writes.map(x=>[ids(x.favorites),ids(x.playlists),ids(x.recent)]));
 }finally{releaseGet();releaseRecovery();await context.close();}
}
(async()=>{const browser=await chromium.launch({headless:true});try{for(const kind of ['guest','authenticated','fresh','retry'])await run(browser,kind);}finally{await browser.close();}})().catch(e=>{console.error(e);process.exitCode=1;});
