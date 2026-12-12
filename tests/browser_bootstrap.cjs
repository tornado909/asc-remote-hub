'use strict';
const assert=require('node:assert/strict');
const fs=require('node:fs');
const vm=require('node:vm');
const path=require('node:path');
const root=path.resolve(__dirname,'../server/static');

class FakeNode {
  constructor(id=''){this.id=id;this.textContent='';this.hidden=false;this.checked=false;
    this.listeners={};this.children=[];this.value='';this.style={};this.attrs={};
    this.className='';this.classList={toggle:(key,value)=>{this.attrs[key]=value;},add:key=>{this.attrs[key]=true;}};
    this.autocomplete='';this.disabled=false;this.open=false;}
  addEventListener(name,callback){this.listeners[name]=callback;}
  append(...children){this.children.push(...children);}
  replaceChildren(...children){this.children=children;}
  get options(){return this.children;}
  setAttribute(name,value){this.attrs[name]=value;}
  scrollIntoView(){}
}

function setup(view,{session=true,badLogin=false}={}){
  const ids=new Map();
  const guestIds=new Set([...fs.readFileSync(path.join(root,'login.html'),'utf8').matchAll(/\bid="([^"]+)"/g)].map(m=>m[1]));
  const get=id=>{if(!ids.has(id))ids.set(id,new FakeNode(id));return ids.get(id);};
  get('errors-days').value='30';
  get('install-pair-display').hidden=true;
  get('auth-email').value='person@example.test';
  get('auth-password').value='test-password';
  const replaced=[],requests=[];
  const fetch=async(endpoint,options={})=>{
    requests.push({endpoint,options});
    let status=200,data={ok:true};
    if(endpoint==='/api/me') data={authenticated:session,email:'person@example.test',
      csrf:'csrf-abc',diagnostic:false,is_admin:false};
    else if(endpoint==='/api/devices') data={devices:[]};
    else if(endpoint==='/api/usage') data={total:42,errors:1,daily:[{day:'2026-10-25',tool:'run_command',calls:42,errors:1}]};
    else if(endpoint==='/api/oauth/connections') data={connections:[]};
    else if(endpoint.startsWith('/api/errors?')) data={total:1,events:[],offset:0,has_more:false};
    else if(endpoint==='/api/login' && badLogin){status=401;data={error:'Invalid credentials'};}
    else if(endpoint==='/api/register' || endpoint==='/api/login')data={ok:true,csrf:'newcsrf'};
    else if(endpoint==='/api/logout')data={ok:true};
    else if(endpoint==='/api/devices/pair')data={pairing_code:'TEST_TEST_TEST'};
    else if(endpoint==='/api/account/diagnostics')data={diagnostic:true};
    else throw new Error('Unexpected mocked endpoint '+endpoint);
    return {status,ok:status<400,json:async()=>data};
  };
  const context={
    fetch,navigator:{userAgent:'Windows',clipboard:{writeText:async()=>{}}},
    location:{origin:'https://hub.example.net',replace:target=>replaced.push(target)},
    document:{getElementById:id=>view==='auth'&&!guestIds.has(id)?null:get(id),createElement:kind=>new FakeNode(kind)},
    URLSearchParams,Option:function(label,value){this.label=label;this.value=value;},
    Date,Set,JSON,String,Number,console,confirm:()=>true
  };
  const load=filename=>vm.runInNewContext(fs.readFileSync(path.join(root,filename),'utf8'),context,
    {timeout:2000,filename});
  load('common.js');
  load(view==='auth'?'auth.js':'dashboard.js');
  return {get,replaced,requests,location:context.location};
}

async function run(){
  const guest=setup('auth');
  await guest.get('auth-form').listeners.submit({preventDefault(){}});
  assert.deepEqual(guest.replaced,['/'],'Successful login must navigate to server-rendered view');
  assert(guest.requests.some(r=>r.endpoint==='/api/login'));
  assert(!guest.requests.some(r=>r.endpoint==='/api/devices'));

  const register=setup('auth');
  register.get('tab-register').listeners.click();
  assert.equal(register.get('auth-submit').textContent,'Зарегистрироваться');
  await register.get('auth-form').listeners.submit({preventDefault(){}});
  assert.deepEqual(register.replaced,['/']);
  assert(register.requests.some(r=>r.endpoint==='/api/register'));
  const bad=setup('auth',{badLogin:true});
  await bad.get('auth-form').listeners.submit({preventDefault(){}});
  assert.equal(bad.replaced.length,0);
  assert.equal(bad.get('auth-notice').textContent,'Invalid credentials');

  const signedIn=setup('dashboard',{session:true});
  await new Promise(r=>setTimeout(r,80));
  assert.equal(signedIn.get('email').textContent,'person@example.test');
  assert.equal(signedIn.get('install-command').textContent,'npx --yes https://hub.example.net/cli.tgz');
  signedIn.get('install-linux').listeners.click();
  assert(signedIn.get('install-command').textContent.includes('/bootstrap.sh'));
  assert(!signedIn.get('install-command').textContent.includes('npx'));
  assert(signedIn.get('install-deps-command').textContent.includes('--deps-only'));
  assert(signedIn.get('manage-unpair-command').textContent.includes('--unpair'));
  signedIn.get('install-win').listeners.click();
  assert.equal(signedIn.get('install-command').textContent,'npx --yes https://hub.example.net/cli.tgz');
  assert(signedIn.get('manage-unpair-command').textContent.includes('npx --yes'));
  assert(!signedIn.requests.some(r=>r.endpoint==='/api/usage'),
    'The Devices landing view must not fetch usage statistics');
  assert.equal(signedIn.get('devices').attrs['aria-busy'],'false');
  assert.equal(signedIn.get('refresh').disabled,false);
  assert.equal(signedIn.get('userbar').children[0].textContent,'Выйти');
  assert.equal(signedIn.get('view-devices').hidden,false,'Devices is the only default page');
  for(const name of ['connect','usage','apps','settings']){
    assert.equal(signedIn.get('view-'+name).hidden,true,'Other pages hidden by default: '+name);
  }
  assert(!signedIn.requests.some(r=>r.endpoint==='/api/oauth/connections'),
    'OAuth data should be lazy-loaded');
  await signedIn.get('pair').listeners.click();
  assert.equal(signedIn.location.hash,'#connect');
  assert.equal(signedIn.get('view-devices').hidden,true);
  assert.equal(signedIn.get('view-connect').hidden,false);
  assert.equal(signedIn.get('install-pair-display').hidden,true,'No pairing code until requested');
  await signedIn.get('install-create-pair').listeners.click();
  assert.equal(signedIn.get('install-pair-code').textContent,'TEST_TEST_TEST');
  assert.equal(signedIn.get('install-create-pair').disabled,false);
  signedIn.get('nav-usage').listeners.click({preventDefault(){}});
  await new Promise(r=>setTimeout(r,10));
  assert.equal(signedIn.get('view-usage').hidden,false);
  assert.equal(signedIn.get('total-calls').textContent,'42');
  assert.equal(signedIn.get('usage').attrs['aria-busy'],'false');
  assert.equal(signedIn.get('usage-refresh').disabled,false);
  const callRow=signedIn.get('usage').children[0];
  assert.equal(callRow.children[0].textContent,'25.10.2026');
  assert.equal(callRow.children[1].textContent,'run_command');
  assert.equal(callRow.children[2].textContent,'42');
  assert.equal(callRow.children[3].textContent,'1');
  assert(signedIn.requests.some(r=>r.endpoint==='/api/usage'),
    'Usage statistics must load when their tab opens');
  signedIn.get('nav-apps').listeners.click({preventDefault(){}});
  await new Promise(r=>setTimeout(r,10));
  assert.equal(signedIn.get('view-apps').hidden,false);
  assert(signedIn.requests.some(r=>r.endpoint==='/api/oauth/connections'),
    'Only opening Apps should fetch OAuth connections');
  signedIn.get('nav-settings').listeners.click({preventDefault(){}});
  assert.equal(signedIn.get('view-settings').hidden,false);
  await signedIn.get('userbar').listeners.click({target:{id:'logout'}});
  assert.deepEqual(signedIn.replaced,['/']);
  assert(signedIn.requests.some(r=>r.endpoint==='/api/logout'
    && r.options.headers['X-ASC-CSRF']==='csrf-abc'));

  const expired=setup('dashboard',{session:false});
  await new Promise(r=>setTimeout(r,50));
  assert.deepEqual(expired.replaced,['/']);
  assert(!expired.requests.some(r=>r.endpoint==='/api/devices'));

  console.log('UI_SCRIPTS_OK guest_login failure dashboard_logout expired_session installer');
}
run().catch(e=>{console.error(e);process.exitCode=1;});
