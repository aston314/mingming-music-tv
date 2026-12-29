/* Real production document and scripts, completely intercepted offline
 * transport. Paused synthetic native snapshot; no audio is ever started. */
const assert=require('node:assert/strict'),path=require('node:path'),fs=require('node:fs'),{chromium}=require('playwright');
const root=path.join(__dirname,'..','ui');
const title='这是一首完整显示的测试长歌名现场版本';
const extreme='特别长的纯合成测试歌曲标题不包含任何真实音乐内容'.repeat(8);
const song=i=>({id:'song-'+i,name:i===0?title:'合成歌曲 '+i,artist:'合成歌手',album:'合成专辑',dt:180000,type:'wy',picUrl:'/cover/'+i});
const songs=Array.from({length:20},(_,i)=>song(i)),lists=Array.from({length:15},(_,i)=>({id:'playlist-'+i,name:'合成歌单 '+i,trackCount:20,coverImgUrl:'/cover/'+i}));
async function run(browser,size,legacy){
 const context=await browser.newContext({viewport:size}),page=await context.newPage(),errors=[];
 let failCatalog=true,failHome=true,failDetail=true,failSearch=true,failAppend=true,slowHome=false,holdHome,homeCalls=0,appendCalls=0;
 await page.addInitScript(({songs,legacy})=>{localStorage.setItem('mingming.sidebarMode','icons');localStorage.setItem('mingming.searchHistory',JSON.stringify(['历史一','历史二']));if(legacy)document.addEventListener('DOMContentLoaded',()=>document.documentElement.classList.add('legacy-layout'));window.fixturePlayback={snapshot:{schema:1,track:songs[0],position:12,duration:180,mode:'list',list:songs},state:'paused',ready:true,wantPlay:false};window.MingmingNativePlayer={read(){return JSON.stringify(window.fixturePlayback)},command(){}};HTMLMediaElement.prototype.play=()=>Promise.reject(Error('No audio in fixture'));},{songs,legacy});
 page.on('pageerror',err=>errors.push(err.message));
 await page.route('**/*',async r=>{
  const u=new URL(r.request().url());
  if(r.request().resourceType()==='media'||u.pathname==='/api/music/url'){errors.push('unexpected audio request');return r.abort();}
  if(u.origin==='http://fixture.test'&&['/','/app.js','/app.css'].includes(u.pathname)){
   const f=u.pathname==='/'?'index.html':u.pathname.slice(1);return r.fulfill({path:path.join(root,f),contentType:f.endsWith('html')?'text/html':f.endsWith('css')?'text/css':'application/javascript'});
  }
  if(u.pathname.startsWith('/api/')||u.pathname==='/health'){
   let data={},status=200;
   const fail=()=>{status=503;data={message:'合成网络故障'};};
   if(u.pathname==='/health')data={capabilities:{fixture:true}};
   if(u.pathname==='/api/library')data={favorites:[],playlists:songs,recent:songs,authenticated:false};
   if(u.pathname==='/api/netease/catalogue'){if(failCatalog)fail();else data={sub:[{category:0,name:'华语'},{category:0,name:'欧美'},{category:1,name:'流行'}]};}
   if(u.pathname==='/api/netease/catplaylists'){homeCalls++;if(slowHome)await new Promise(resolve=>holdHome=resolve);if(failHome)fail();else data={playlists:lists};}
   if(u.pathname==='/api/music/list'){if(failDetail)fail();else data={data:{playlist:{tracks:songs}}};}
   if(u.pathname==='/api/music/search'){const n=Number(new URLSearchParams(r.request().postData()||'').get('page'));if(n>1){appendCalls++;if(failAppend)fail();else data={data:[song(99),song(100)],more:false};}else if(failSearch)fail();else data={data:songs,more:true};}
   if(u.pathname==='/api/music/lrc')data={data:'[00:00]合成测试文字\n[00:30]下一段合成测试文字'};
   if(u.pathname==='/api/netease/comments')data={comments:[],total:0,more:false};
   return r.fulfill({status,json:data});
  }
  if(r.request().resourceType()==='image')return r.fulfill({contentType:'image/svg+xml',body:'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 300 300"><rect width="300" height="300" fill="#577462"/><circle cx="150" cy="150" r="80" fill="#22382a"/></svg>'});
  return r.abort();
 });
 const screenshotDir=process.env.MINGMING_SCREENSHOTS;
 const shot=async key=>{if(screenshotDir){fs.mkdirSync(screenshotDir,{recursive:true});await page.screenshot({path:path.join(screenshotDir,size.width+'-'+(legacy?'legacy':'modern')+'-'+key+'.png')});}};
 const active=()=>page.evaluate(()=>document.activeElement.id||document.activeElement.getAttribute('data-track-id')||document.activeElement.getAttribute('data-playlist-id')||document.activeElement.getAttribute('data-page'));
 const nav=async name=>page.locator('[data-page="'+name+'"]').click();
 const press=async key=>page.keyboard.press(key);
 const checkActive=async value=>{await page.waitForFunction(v=>(document.activeElement.id||document.activeElement.getAttribute('data-track-id')||document.activeElement.getAttribute('data-playlist-id')||document.activeElement.getAttribute('data-page'))===v,value);};
 try{
  await page.goto('http://fixture.test/');await page.waitForSelector('#recommend-retry');assert.equal(await page.locator('#content .page-title').count(),0);await shot('home-error');
  await page.locator('#recommend-catalog-retry').focus();failCatalog=false;await press('Enter');await page.waitForSelector('#recommend-catalog-retry',{state:'detached'});assert.equal(await page.locator('.category-tab:focus').count(),1);
  await page.waitForSelector('#recommend-retry');await page.locator('.subcat-tab.is-active').focus();await press('ArrowDown');await checkActive('recommend-retry');
  failHome=false;slowHome=true;const prev=homeCalls;await press('Enter');await page.waitForFunction(()=>document.getElementById('recommend-retry').getAttribute('aria-disabled')==='true');await press('Enter');assert.equal(await active(),'recommend-retry');assert.equal(homeCalls,prev+1);slowHome=false;holdHome();await page.waitForSelector('.playlist-card');await checkActive('playlist-0');await shot('home');
  // A delayed retry must not steal a newly moved sidebar focus.
  failHome=true;await page.locator('.subcat-tab').last().click();await page.waitForSelector('#recommend-retry');await page.locator('#recommend-retry').focus();failHome=false;slowHome=true;await press('Enter');await page.locator('[data-page="search"]').focus();slowHome=false;holdHome();await page.waitForSelector('.playlist-card');assert.equal(await active(),'search');
  await page.locator('.playlist-card').first().focus();await press('Enter');await page.waitForSelector('#playlist-detail-retry');await checkActive('playlist-detail-retry');await shot('detail-error');failDetail=false;await press('Enter');await page.waitForSelector('#playlist-detail-body .track-row');await checkActive('song-0');await press('Escape');await page.waitForSelector('.playlist-card');await checkActive('playlist-0');
  await nav('search');await page.locator('#search-input').fill('测试');await page.locator('#search-form').evaluate(f=>f.dispatchEvent(new Event('submit',{cancelable:true})));await page.waitForSelector('#search-retry');assert.equal(await page.locator('#search-history').isVisible(),true);
  await page.locator('#search-retry').focus();failSearch=false;await press('Enter');await page.waitForSelector('#search-results .track-row');await checkActive('song-0');assert.equal(await page.locator('#search-history').isVisible(),false);await shot('search-results');
  await page.locator('#search-history-toggle').focus();await press('Enter');assert.equal(await page.locator('#search-history').isVisible(),true);await checkActive('search-history-toggle');await shot('search-history');await press('Enter');assert.equal(await page.locator('#search-history').isVisible(),false);await checkActive('search-history-toggle');
  await page.locator('#search-results .track-row').last().focus();await page.waitForSelector('#search-more-retry');const count=appendCalls;await page.waitForTimeout(120);assert.equal(appendCalls,count,'no automatic retry loop');
  assert.equal(await page.locator('#search-results .track-row').count(),20);await press('ArrowDown');await checkActive('search-more-retry');failAppend=false;await press('Enter');await page.waitForSelector('[data-track-id="song-99"]');await checkActive('song-99');assert.equal(await page.locator('#search-results .track-row').count(),22);
  await nav('queue');assert.equal(await page.locator('#content .page-title,#recent-current-track').count(),0);assert.equal(await page.locator('#content .track-row').count(),20);await shot('queue');
  await page.locator('[data-library-tab="recent"]').focus();await press('Enter');assert.equal(await page.locator('#content .page-title,#recent-current-track').count(),0);assert.equal(await page.locator('#content .track-row').count(),20);
  assert.equal(await page.locator('[data-library-tab="recent"]:focus').count(),1);
  await nav('favorites');assert.match(await page.locator('#content').innerText(),/选中歌曲旁的爱心/);assert.equal(await page.locator('#content .empty').evaluate(e=>getComputedStyle(e).borderTopStyle),'none');await shot('favorites-empty');
  const icons=await page.evaluate(()=>[...document.querySelectorAll('[data-page="favorites"] svg,[data-page="support"] svg')].map(e=>e.innerHTML));assert.notEqual(icons[0],icons[1]);
  await page.locator('#now-playing').focus();await press('Enter');await page.waitForSelector('#player-overlay:not([hidden])');await shot('player-normal');
  let layout=await page.locator('#overlay-title').evaluate(e=>{const t=e.getBoundingClientRect(),a=document.getElementById('overlay-favorite').getBoundingClientRect(),p=document.querySelector('.overlay-controls').getBoundingClientRect(),lyrics=document.getElementById('overlay-lyrics').getBoundingClientRect();return {wrap:getComputedStyle(e).whiteSpace,full:e.scrollHeight<=e.clientHeight,line:parseFloat(getComputedStyle(e).lineHeight),height:e.clientHeight,clear:a.left>=t.right-1,controls:p.bottom<=innerHeight-3,lyrics:lyrics.height>200*(window.__tvScale||1)};});
  assert(layout.wrap==='normal'&&layout.full&&layout.height>layout.line&&layout.clear&&layout.controls&&layout.lyrics,JSON.stringify(layout));
  await page.evaluate(extreme=>{window.fixturePlayback.snapshot.track={...window.fixturePlayback.snapshot.track,id:'long',name:extreme};window.MingmingTVForeground();},extreme);await page.waitForFunction(()=>document.getElementById('overlay-title').classList.contains('title-scrollable'));await shot('player-extreme');
  await page.locator('#overlay-favorite').focus();await press('ArrowLeft');await checkActive('overlay-title');await press('ArrowDown');assert(await page.locator('#overlay-title').evaluate(e=>e.scrollTop>0));for(let i=0;i<50&&await active()==='overlay-title';i++)await press('ArrowDown');await checkActive('overlay-seek');await press('ArrowDown');await checkActive('overlay-play');await press('Escape');await checkActive('now-playing');
  assert.deepEqual(errors,[]);console.log('UX refinement passed',size,legacy,layout);
 }finally{if(holdHome)holdHome();await context.close();}
}
(async()=>{const browser=await chromium.launch({headless:true});try{for(const size of [{width:960,height:540},{width:1280,height:720},{width:1920,height:1080}])for(const legacy of [false,true])await run(browser,size,legacy);}finally{await browser.close();}})().catch(e=>{console.error(e);process.exitCode=1;});
