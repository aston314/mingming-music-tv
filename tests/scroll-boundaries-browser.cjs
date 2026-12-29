/* Offline production-entry scrollport regression. No music or real account API. */
const assert=require('node:assert/strict'),path=require('node:path'),fs=require('node:fs'),{chromium}=require('playwright');
const root=path.join(__dirname,'..','ui');
const songs=Array.from({length:20},(_,i)=>({id:'song-'+i,name:'合成歌曲 '+i,artist:'合成歌手',album:'合成专辑',dt:180000,type:'wy',picUrl:'/cover/'+i,ar:[{id:'a1',name:'合成歌手'}]}));
const lists=Array.from({length:20},(_,i)=>({id:'playlist-'+i,name:'合成歌单 '+i,trackCount:20,coverImgUrl:'/cover/'+i}));
const longNotes=Array.from({length:30},(_,i)=>'更新说明第 '+(i+1)+' 行：合成文字，实际滚动边界检查。').join('\n');
async function run(browser,size,legacy){
 const context=await browser.newContext({viewport:size,isMobile:legacy,hasTouch:legacy,deviceScaleFactor:1}),page=await context.newPage(),errors=[],checks=[];
 await page.addInitScript(({songs,legacy,longNotes})=>{localStorage.setItem('mingming.sidebarMode','icons');if(legacy)document.addEventListener('DOMContentLoaded',()=>document.documentElement.classList.add('legacy-layout'));window.fixturePlayback={snapshot:{schema:1,track:songs[0],position:12,duration:180,mode:'list',list:songs,listSource:'queue'},state:'paused',ready:true,wantPlay:false};window.MingmingNativePlayer={read(){return JSON.stringify(window.fixturePlayback)},command(){}};window.mockUpdate={supported:true,current_version:'0.1.48',current_code:49,available:true,latest_version:'0.1.49',latest_code:50,state:'available',latest_notes:longNotes};window.MingmingTVUpdates={getStatus(){return JSON.stringify(window.mockUpdate)},tick(){},check(){},install(){}};HTMLMediaElement.prototype.play=()=>Promise.reject(Error('No audio'));},{songs,legacy,longNotes});
 page.on('pageerror',err=>errors.push(err.message));
 await page.route('**/*',async r=>{
  const u=new URL(r.request().url());
  if(r.request().resourceType()==='media'||u.pathname==='/api/music/url'){errors.push('media request');return r.abort();}
  if(u.origin==='http://fixture.test'&&['/','/app.js','/app.css'].includes(u.pathname)){const f=u.pathname==='/'?'index.html':u.pathname.slice(1);return r.fulfill({path:path.join(root,f),contentType:f.endsWith('html')?'text/html':f.endsWith('css')?'text/css':'application/javascript'});}
  if(u.pathname.startsWith('/api/')||u.pathname==='/health'){
   let data={},status=200;
   if(u.pathname==='/health')data={capabilities:{fixture:true}};
   if(u.pathname==='/api/library')data={favorites:songs,playlists:songs,recent:songs,authenticated:false};
   if(u.pathname==='/api/netease/catalogue')data={sub:[{category:0,name:'华语'},{category:0,name:'欧美'},{category:1,name:'流行'}]};
   if(u.pathname==='/api/netease/catplaylists')data={playlists:lists};
   if(u.pathname==='/api/music/list')data={data:{playlist:{tracks:songs,id:new URLSearchParams(r.request().postData()||'').get('id'),name:'测试榜单',trackCount:20,coverImgUrl:'/cover/0'}}};
   if(u.pathname==='/api/music/search')data={data:songs,more:false};
   if(u.pathname==='/api/netease/artist')data={artist:{id:'a1',name:'合成歌手',musicSize:20,albumSize:20,picUrl:'/cover/0'},hotSongs:songs};
   if(u.pathname==='/api/netease/artist/albums')data={hotAlbums:lists.map(x=>({...x,size:20,publishTime:1735689600000,picUrl:x.coverImgUrl})),more:false};
   if(u.pathname==='/api/music/lrc')data={data:'[00:00]合成测试文字\n[00:10]中间合成测试文字\n[00:30]下一段合成测试文字'};
   if(u.pathname==='/api/netease/comments')data={comments:Array.from({length:10},(_,i)=>({user:{nickname:'合成评论者'+i,avatarUrl:'/cover/'+i},content:'合成评论文字。'.repeat(i===4?75:3),timeStr:'今天'})),total:10,more:false};
   if(u.pathname==='/api/scan'){status=503;data={message:'合成扫码不可用'};}
   return r.fulfill({status,json:data});
  }
  if(r.request().resourceType()==='image')return r.fulfill({contentType:'image/svg+xml',body:'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 300 300"><rect width="300" height="300" fill="#577462"/></svg>'});return r.abort();
 });
 const screenshotDir=process.env.MINGMING_SCREENSHOTS,shot=async label=>{if(screenshotDir){fs.mkdirSync(screenshotDir,{recursive:true});await page.screenshot({path:path.join(screenshotDir,size.width+'-'+(legacy?'legacy':'modern')+'-'+label+'.png')});}};
 const press=async key=>page.keyboard.press(key),nav=async name=>page.locator('[data-page="'+name+'"]').click();
 const focus=async selector=>{await page.locator(selector).focus();};
 const geometry=async selector=>page.evaluate(selector=>{const root=document.querySelector(selector),active=document.activeElement,t=active.closest('.track-row')||active,p=root.getBoundingClientRect(),a=t.getBoundingClientRect(),scale=window.__tvScale||1,clientTop=p.top+root.clientTop*scale;return {offset:root.scrollTop,max:Math.max(0,root.scrollHeight-root.clientHeight),r:[(a.top-clientTop)/scale,(clientTop+root.clientHeight*scale-a.bottom)/scale],active:active.id||active.getAttribute('data-track-id')||active.getAttribute('data-playlist-id')||active.getAttribute('data-album-id')||active.textContent.slice(0,35),inside:root.contains(active),client:root.clientHeight};},selector);
 async function edge(selector,direction,label,shouldOverflow=true){const m=await geometry(selector);if(shouldOverflow)assert(m.max>5,label+' not actually overflowing '+JSON.stringify(m));assert(m.inside,label+' focus outside '+JSON.stringify(m));assert(Math.abs(m.offset-(direction==='top'?0:m.max))<=1,label+' offset '+JSON.stringify(m));assert(m.r[0]>=3&&m.r[1]>=3,label+' ring '+JSON.stringify(m));checks.push({label,...m});await shot(label);}
 async function walk(selector,direction,limit=50,expected){const key=direction==='top'?'ArrowUp':'ArrowDown';for(let i=0;i<limit;i++){const m=await geometry(selector);if(m.inside&&Math.abs(m.offset-(direction==='top'?0:m.max))<=1&&(!expected||await page.evaluate(sel=>document.activeElement.matches(sel),expected)))return;await press(key);}throw Error('walk did not reach '+direction+' '+selector+' '+JSON.stringify(await geometry(selector)));}
 try{
  await page.goto('http://fixture.test/');await page.waitForSelector('.playlist-card:nth-child(20)');
  // WebView viewport refresh can run while page replacement temporarily leaves
  // document.body focused. Its parent chain reaches Document, not an Element.
  await page.evaluate(()=>{if(document.activeElement)document.activeElement.blur();window.refreshViewport();});
  await page.waitForTimeout(160);assert.deepEqual(errors,[]);

  await focus('.category-tab:first-child');await press('ArrowDown');await press('ArrowDown');await walk('#content','bottom',50,'.playlist-card:nth-child(n+16)');await edge('#content','bottom','home-bottom');
  // Last visual row: not only final DOM card. Verify the actual downward path
  // from another column lands at max without clipping the border.
  await focus('.playlist-card:nth-child(12)');await press('ArrowDown');await edge('#content','bottom','home-last-row-other-column');
  await focus('.playlist-card:nth-child(12)');await press('ArrowUp');let interior=await geometry('#content');assert(interior.offset>0&&interior.offset<interior.max,'interior not forced edge '+JSON.stringify(interior));
  await walk('#content','top',50,'.category-tab');await edge('#content','top','home-top');
  // Ranking detail title above first song, and footer padding after last.
  await nav('playlists');await page.waitForSelector('.playlist-card:nth-child(8)');await focus('.playlist-card:first-child');await press('Enter');await page.waitForSelector('#playlist-detail-body .track-row:last-child');await edge('#content','top','detail-top');await walk('#content','bottom',50,'[data-track-id="song-19"]');await edge('#content','bottom','detail-bottom');await walk('#content','top',50,'[data-track-id="song-0"]');await edge('#content','top','detail-restored-title');await press('Escape');await page.waitForSelector('.playlist-card');
  await nav('search');await page.locator('#search-input').fill('合成');await page.locator('#search-form').evaluate(f=>f.dispatchEvent(new Event('submit',{cancelable:true})));await page.waitForSelector('#search-results .track-row:last-child');
  await focus('#search-results .track-row:first-child');await walk('#content','bottom',50,'[data-track-id="song-19"]');await edge('#content','bottom','search-bottom');
  const tail=await page.locator('#search-more').evaluate(e=>{const r=e.getBoundingClientRect(),p=document.getElementById('content').getBoundingClientRect();return r.bottom<=p.bottom;});assert(tail,'search completion text visible');await walk('#content','top',50,'.search-bar .focusable');await edge('#content','top','search-top');
  for(const section of ['queue','favorites']){await nav(section);await page.waitForSelector('#content .track-row:last-child');await focus('#content .track-row:first-child');await walk('#content','bottom',50,'[data-track-id="song-19"]');await edge('#content','bottom',section+'-bottom');await walk('#content','top',50,section==='queue'?'.library-tabs .tab':'[data-track-id="song-0"]');await edge('#content','top',section+'-top');}
  // Artist album and details are the same main clipping port but differ in
  // the nonfocusable leading hero and trailing pagination/status.
  await focus('#content .track-row:first-child');await press('ArrowRight');await press('Enter');await page.locator('[data-share-action="artist"]').click();await page.waitForSelector('#artist-albums-tab');await page.locator('#artist-albums-tab').click();await page.waitForSelector('.album-card:nth-child(20)');await focus('.album-card:first-child');await walk('#content','bottom',50,'.album-card:nth-child(n+16)');await edge('#content','bottom','albums-bottom');await walk('#content','top',50,'.detail-tabs .tab');await edge('#content','top','artist-top');
  await nav('settings');assert.equal(await page.locator('#settings-pane').evaluate(e=>e.scrollHeight-e.clientHeight),0); // normal compact category fits
  // Force an actually overflowing settings rail/pane at the same logical
  // scale to exercise wrapped/short-window conditions rather than mock scrollTop.
  await page.addStyleTag({content:'.settings-rail{max-height:130px}.settings-pane{max-height:230px}'});
  await press('ArrowDown');await press('ArrowDown');await edge('#settings-rail','bottom','settings-rail-bottom');
  await press('ArrowRight');await edge('#settings-pane','top','settings-pane-top');await press('ArrowDown');await page.waitForFunction(()=>document.activeElement.id==='settings-release-notes');await edge('#settings-pane','bottom','settings-pane-bottom');
  // Long notes are an actual focusable reading subport; final line must be
  // readable without leaving an invisible updater button focused.
  const notes=page.locator('#settings-release-notes');assert(await notes.evaluate(e=>e.scrollHeight>e.clientHeight));for(let i=0;i<20;i++){if(await notes.evaluate(e=>e.scrollTop+e.clientHeight>=e.scrollHeight-1))break;await press('ArrowDown');}
  assert(await notes.evaluate(e=>e.scrollTop+e.clientHeight>=e.scrollHeight-1));assert.equal(await page.evaluate(()=>document.activeElement.id),'settings-release-notes');await shot('settings-notes-end');
  for(let i=0;i<20;i++){if(await notes.evaluate(e=>e.scrollTop<=1))break;await press('ArrowUp');}
  await press('ArrowUp');await edge('#settings-pane','top','settings-pane-back-top');
  await press('ArrowLeft');await press('ArrowUp');await press('ArrowUp');await edge('#settings-rail','top','settings-rail-top');
  // Account/scan/login/support/exit dialogs: verify current sizes and Back;
  // constrained scan modal exercises its real scrollport.
  await nav('account');await focus('#account-scan-login');await press('Enter');await page.waitForSelector('#scan-cancel');await page.addStyleTag({content:'.scan-modal{max-height:290px}'});await focus('#scan-close');await edge('#scan-dialog','top','scan-top');await press('ArrowDown');await edge('#scan-dialog','bottom','scan-bottom');await press('Escape');assert.equal(await page.evaluate(()=>document.activeElement.id),'account-scan-login');
  await focus('#account-login');await press('Enter');await page.waitForSelector('#auth-user');await press('Escape');assert.equal(await page.evaluate(()=>document.activeElement.id),'account-login');
  await nav('support');await focus('.support-card:first-child');await press('Enter');await page.waitForSelector('#support-close');await press('Escape');assert.equal(await page.locator('.support-card:focus').count(),1);
  await focus('#queue-open');await press('Enter');await page.waitForSelector('.queue-popup-list .track-row:last-child');await walk('.queue-popup-list','bottom',50,'.track-row:last-child');await edge('.queue-popup-list','bottom','queue-popup-bottom');await walk('.queue-popup-list','top',50,'.track-row:first-child');await edge('.queue-popup-list','top','queue-popup-top');await press('Escape');assert.equal(await page.evaluate(()=>document.activeElement.id),'queue-open');
  await focus('#now-playing');await press('Enter');await page.waitForSelector('#overlay-comments .comment:last-child');await focus('#overlay-comments .comment:first-child');await edge('#overlay-comments','top','comments-top');await walk('#overlay-comments','bottom',70,'.comment:last-child');await edge('#overlay-comments','bottom','comments-bottom');await walk('#overlay-comments','top',70,'.comment:first-child');await edge('#overlay-comments','top','comments-return-top');await press('Escape');assert.equal(await page.evaluate(()=>document.activeElement.id),'now-playing');
  assert.deepEqual(errors,[]);console.log('scroll boundaries',size,legacy,checks.map(c=>[c.label,c.offset,c.max]));
 }finally{await context.close();}
}
(async()=>{const browser=await chromium.launch({headless:true});try{for(const size of [{width:960,height:540},{width:1280,height:720},{width:1920,height:1080}])for(const legacy of [false,true])await run(browser,size,legacy);}finally{await browser.close();}})().catch(e=>{console.error(e);process.exitCode=1;});
