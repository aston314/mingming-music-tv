/* Offline entry-point fixture: all requests are intercepted; never plays audio. */
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const {chromium} = require('playwright');
const root = path.join(__dirname, '..', 'ui');
const long = '这是完整自然换行的测试歌单标题·很长的中英文名称 LongPlaylistNameWithoutSpaces 仍需全部显示';
const names = ['短标题', long, '中等长度歌单标题', 'Another mixed-language playlist', '怀旧精选', '下一排歌单'];
const covers = ['#477658','#84664a','#385e76','#79556f','#637946'];
const playlists = Array.from({length: 15}, (_, i) => ({id: 'mock-' + i, name: names[i % names.length], coverImgUrl: '/art/' + i, trackCount: 30 + i}));
const songs = [{id: 's1', name: long, artist: '测试歌手', ar:[{id:'a1',name:'测试歌手'}], type:'wy', dt:180000, picUrl:'/art/1'}, {id:'s2', name:'短标题歌曲', artist:'测试歌手', type:'wy', dt:180000, picUrl:'/art/2'}];
const catalogue = {sub:[{name:'华语',category:0},{name:'欧美',category:0},{name:'摇滚',category:1},{name:'流行',category:1},{name:'学习',category:2},{name:'快乐',category:3},{name:'经典',category:4}]};
async function run(browser, size, mode, legacy, screenshotsDir) {
 const context = await browser.newContext({viewport:size});
 const page = await context.newPage();
 let realistic=false; const errors=[]; page.on('pageerror', e=>errors.push(e.message));
 await page.addInitScript(({mode,legacy})=>{localStorage.setItem('mingming.sidebarMode',mode); if(legacy){ const old=Element.prototype.getBoundingClientRect; Element.prototype.getBoundingClientRect=function(){ const r=old.apply(this,arguments); if(this.parentNode && this.parentNode.style && this.parentNode.style.left==='-1000px') return {top:r.top,left:-1000,right:r.right,bottom:r.bottom,width:r.width,height:r.height}; return r; }; }},{mode,legacy});
 await page.route('**/*', async route=>{
  const u=new URL(route.request().url());
  if(route.request().resourceType()==='media'||u.pathname==='/api/music/url'){errors.push('Unexpected playback request');return route.abort();}
  if(u.origin==='http://music-fixture.test' && ['/', '/app.js','/app.css'].includes(u.pathname)){
   const f=u.pathname==='/'?'index.html':u.pathname.slice(1);return route.fulfill({path:path.join(root,f),contentType:f.endsWith('.html')?'text/html':f.endsWith('.css')?'text/css':'application/javascript'});
  }
  if (u.pathname.startsWith('/api/') || u.pathname==='/health') {
   let data={};
   if(u.pathname==='/health') data={capabilities:{fixture:true}};
   if(u.pathname==='/api/library') data={favorites:songs,playlists:songs,recent:songs};
   if(u.pathname==='/api/netease/catalogue') data=catalogue;
   if(u.pathname==='/api/netease/catplaylists') data={playlists:realistic?playlists.map((x,i)=>({...x,name:['精选流行歌曲','雨天的温柔音乐｜适合独处时慢慢聆听','经典华语好歌','独立音乐精选合集','安静夜晚·轻松治愈旋律'][i%5]})):playlists};
   if(u.pathname==='/api/netease/artist') data={artist:{id:'a1',name:'测试歌手',musicSize:2,albumSize:15,picUrl:'/art/0'},hotSongs:songs};
   if(u.pathname==='/api/netease/artist/albums') data={hotAlbums:playlists.map(x=>({id:x.id,name:x.name,picUrl:x.coverImgUrl,size:12,publishTime:1735689600000})),more:false};
   if(u.pathname==='/api/music/list') {const id=new URLSearchParams(route.request().postData()||'').get('id'); data={data:{playlist:{id,name:long,coverImgUrl:'/art/0',trackCount:42,tracks:songs}}};}
   return route.fulfill({json:data});
  }
  // Never access real covers, music URLs, or service APIs.
  if(route.request().resourceType()==='image'){const index=Number((u.pathname.match(/\d+/)||[0])[0]);return route.fulfill({contentType:'image/svg+xml',body:`<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 300 300"><rect width="300" height="300" fill="${covers[index%covers.length]}"/><circle cx="150" cy="125" r="70" fill="#c5d3aa" opacity=".7"/><path d="M40 290Q40 180 150 180T260 290" fill="#172d25"/><text x="20" y="35" font-size="24" fill="white">FIXTURE ${index}</text></svg>`});}
  return route.abort();
 });
 await page.goto('http://music-fixture.test/');
 await page.waitForSelector('.playlist-card:nth-child(15)');
 if(legacy) await page.evaluate(()=>document.documentElement.classList.add('legacy-layout'));
 // The entire rail must stay still on standard TV canvases: not just the
 // focused item but all icon coordinates and the brand. Test the actual
 // D-pad route to Settings and the footer, then back up.
 const railGeometry=()=>page.evaluate(()=>{const r=document.querySelector('.sidebar');return {scroll:r.scrollTop,max:r.scrollHeight-r.clientHeight,innerScroll:r.querySelector('.sidebar-nav').scrollTop,innerMax:r.querySelector('.sidebar-nav').scrollHeight-r.querySelector('.sidebar-nav').clientHeight,brand:document.querySelector('.sidebar-brand').getBoundingClientRect().top,icons:Array.from(r.querySelectorAll('.nav-icon'),x=>x.getBoundingClientRect().top),focus:document.activeElement.getAttribute('data-page')};});
 for(const large of [false,true]){
  await page.evaluate(large=>document.getElementById('app').classList.toggle('text-scale-large',large),large);
  await page.locator('#nav-recommend').focus();
  const initial=await railGeometry();assert(initial.max<=1&&initial.scroll===0&&initial.innerMax<=1&&initial.innerScroll===0,'rail fits without scroll '+JSON.stringify({size,mode,legacy,large,initial}));
  for(let i=0;i<7;i++)await page.keyboard.press('ArrowDown');
  const bottom=await railGeometry();assert.equal(bottom.focus,'settings');assert.equal(bottom.scroll,0);assert.equal(bottom.innerScroll,0);assert.equal(bottom.brand,initial.brand);assert.deepEqual(bottom.icons,initial.icons);
  await page.keyboard.press('ArrowDown');assert.equal(await page.evaluate(()=>document.activeElement.id),'now-playing');
  await page.keyboard.press('ArrowUp');assert.equal((await railGeometry()).scroll,0);
  await page.locator('#nav-settings').focus();for(let i=0;i<7;i++)await page.keyboard.press('ArrowUp');
  const top=await railGeometry();assert.equal(top.focus,'recommend');assert.equal(top.scroll,0);assert.equal(top.innerScroll,0);assert.deepEqual(top.icons,initial.icons);
 }
 await page.evaluate(()=>document.getElementById('app').classList.remove('text-scale-large'));
 const m=await page.evaluate(()=>{const cards=[...document.querySelectorAll('.playlist-card')], r=cards[0].getBoundingClientRect(); const box=document.querySelector('.playlist-grid'); const c=cards[1].querySelector('strong'),s=cards[0].querySelector('strong');return {count:cards.filter(x=>Math.abs(x.getBoundingClientRect().top-r.top)<1).length,short:s.offsetHeight,long:c.offsetHeight,line:parseFloat(getComputedStyle(c).lineHeight),wrap:getComputedStyle(c).whiteSpace,full:c.scrollHeight===c.clientHeight,gridWidth:box.clientWidth,first:r.width,coverAligned:Math.abs(cards[0].querySelector('.playlist-cover').getBoundingClientRect().top-cards[1].querySelector('.playlist-cover').getBoundingClientRect().top)<1,legacy:document.documentElement.classList.contains('legacy-layout')};});
 assert.equal(m.count,5,JSON.stringify({size,mode,legacy,m})); assert.equal(m.wrap,'normal');assert(m.full&&m.long>2*m.line&&m.short<=m.line+1&&m.coverAligned,JSON.stringify(m));
 await page.locator('.category-tab').first().focus(); await page.keyboard.press('ArrowRight'); assert.equal(await page.locator('.category-tab:focus').getAttribute('data-category-index'),'1');
 const states=await page.evaluate(()=>{const active=document.querySelector('.category-tab.is-active'), focus=document.activeElement; return {a:getComputedStyle(active).color,b:getComputedStyle(active,':after').width,c:getComputedStyle(active).borderTopColor,d:getComputedStyle(focus).borderTopColor,e:getComputedStyle(focus,':after').content};});
 assert.equal(states.a,'rgb(243, 246, 241)');assert.equal(states.b,'26px');assert.equal(states.c,'rgba(0, 0, 0, 0)');assert.equal(states.d,'rgb(255, 255, 255)');assert.equal(states.e,'none');
 await page.keyboard.press('Enter');await page.waitForSelector('.playlist-card:nth-child(15)'); assert.equal(await page.locator('.category-tab:focus').getAttribute('aria-pressed'),'true'); assert.equal(await page.locator('.subcat-tab.is-active').getAttribute('aria-pressed'),'true');
 assert.notEqual(await page.locator('.subcat-tab.is-active').evaluate(e=>getComputedStyle(e).backgroundColor),'rgba(0, 0, 0, 0)');
 await page.keyboard.press('ArrowDown'); assert(await page.locator('.subcat-tab:focus').count()); await page.keyboard.press('ArrowDown');assert(await page.locator('.playlist-card:focus').count());
 await page.locator('.playlist-card').first().focus(); const first=await page.evaluate(()=>{const a=document.activeElement.getBoundingClientRect(),p=document.getElementById('content').getBoundingClientRect(),ring=4*(window.__tvScale||1);return a.top>=p.top+ring&&a.left>=p.left+ring&&a.right<=p.right-ring;});assert(first,'first card focus not clipped');await page.keyboard.press('ArrowRight');assert.equal(await page.locator('.playlist-card:focus').getAttribute('data-playlist-id'),'mock-1');await page.keyboard.press('ArrowDown');assert.equal(await page.locator('.playlist-card:focus').getAttribute('data-playlist-id'),'mock-6');
 await page.locator('.playlist-card').nth(14).focus();const last=await page.evaluate(()=>{const a=document.activeElement.getBoundingClientRect(),p=document.getElementById('content').getBoundingClientRect(),ring=4*(window.__tvScale||1);return {bottom:a.bottom<=p.bottom-ring,left:a.left>=p.left+ring,right:a.right<=p.right-ring};});assert(last.bottom&&last.left&&last.right,JSON.stringify(last));
 if(screenshotsDir){await page.locator('.category-tab:first-child').focus();await page.screenshot({path:path.join(screenshotsDir,`${size.width}-${mode}-${legacy?'legacy':'modern'}-home.png`)});}
 await page.locator('.playlist-card').nth(1).focus(); await page.keyboard.press('Enter');await page.waitForSelector('#playlist-detail-body .track-row');assert.equal(await page.locator('.page-title h1').textContent(),long); assert(await page.locator('.track-info strong').first().evaluate(e=>e.scrollHeight===e.clientHeight&&getComputedStyle(e).whiteSpace==='normal'));
 await page.keyboard.press('Escape');await page.waitForSelector('.playlist-card:nth-child(15)');await page.waitForFunction(()=>document.activeElement.getAttribute('data-playlist-id')==='mock-1');
 await page.locator('.nav-item[data-page="playlists"]').click();await page.waitForSelector('.playlist-card strong');await page.waitForFunction(()=>document.querySelector('.playlist-card strong').textContent.includes('LongPlaylistName'));
 assert.equal(await page.locator('.playlist-card strong').first().evaluate(e=>getComputedStyle(e).whiteSpace),'normal');
 await page.locator('.nav-item[data-page="queue"]').click();await page.waitForSelector('.library-tabs .tab'); assert.equal(await page.locator('.library-tabs .tab.is-active').evaluate(e=>getComputedStyle(e,':after').width),'26px');
 await page.locator('.library-tabs .tab').last().focus(); await page.keyboard.press('Enter');assert.equal(await page.locator('.library-tabs .tab.is-active').getAttribute('aria-pressed'),'true');
 await page.locator('.nav-item[data-page="search"]').click(); await page.waitForSelector('[data-provider="wy"]');assert.notEqual(await page.locator('[data-provider="wy"]').evaluate(e=>getComputedStyle(e).backgroundColor),'rgba(0, 0, 0, 0)');
 await page.locator('.nav-item[data-page="favorites"]').click();await page.waitForSelector('.track-row');await page.locator('.track-row').first().focus();await page.keyboard.press('ArrowRight');await page.keyboard.press('Enter');await page.locator('[data-share-action="artist"]').click();await page.waitForSelector('#artist-albums-tab');await page.locator('#artist-albums-tab').focus();await page.keyboard.press('Enter');await page.waitForSelector('.album-card:nth-child(15)');
 const album=await page.evaluate(()=>{const cards=[...document.querySelectorAll('.album-card')], a=cards[0],b=cards[1],title=b.querySelector('strong'),meta=b.lastElementChild;return {count:cards.filter(c=>c.getBoundingClientRect().top===a.getBoundingClientRect().top).length,full:title.clientHeight===title.scrollHeight,gap:meta.offsetTop-title.offsetTop-title.offsetHeight,selected:document.getElementById('artist-albums-tab').getAttribute('aria-pressed')};});assert.equal(album.count,5);assert(album.full&&album.gap>=0&&album.selected==='true',JSON.stringify(album));
 if(screenshotsDir){await page.locator('.album-card').nth(1).focus();await page.screenshot({path:path.join(screenshotsDir,`${size.width}-${mode}-${legacy?'legacy':'modern'}-albums.png`)});realistic=true;await page.locator('.nav-item[data-page="recommend"]').click();await page.waitForFunction(()=>document.querySelector('.playlist-card strong')?.textContent==='精选流行歌曲');await page.locator('.category-tab').first().focus();await page.screenshot({path:path.join(screenshotsDir,`${size.width}-${mode}-${legacy?'legacy':'modern'}-realistic.png`)});}
 assert.deepEqual(errors,[]);await context.close();console.log('navigation-density',size,mode,legacy,m);
}
(async()=>{const browser=await chromium.launch({headless:true});try{const screenshotsDir=process.env.MINGMING_SCREENSHOTS;if(screenshotsDir)fs.mkdirSync(screenshotsDir,{recursive:true});for(const size of [{width:960,height:540},{width:1280,height:720},{width:1920,height:1080}]) for(const mode of ['icons','expanded']) for(const legacy of [false,true]) await run(browser,size,mode,legacy,screenshotsDir);}finally{await browser.close();}})().catch(e=>{console.error(e);process.exitCode=1;});
