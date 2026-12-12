'use strict';
const assert=require('node:assert/strict'),fs=require('node:fs'),vm=require('node:vm'),path=require('node:path');
const root=path.resolve(__dirname,'../server/static'),nodes=new Map();
let pixels,width,expiry=null,request=null;
const get=id=>{if(!nodes.has(id))nodes.set(id,{textContent:'',hidden:true,addEventListener(){},setAttribute(){},classList:{toggle(){}}});return nodes.get(id)};
const canvas=get('install-qr');
canvas.getContext=()=>({fillStyle:'#fff',clearRect(){pixels=null},fillRect(x,y,w,h){
 if(!pixels||width!==canvas.width){width=canvas.width;pixels=new Uint8Array(width*width).fill(255)}
 for(let j=y;j<y+h;j++)for(let i=x;i<x+w;i++)pixels[j*width+i]=this.fillStyle==='#000000'?0:255;
}});
const code='A'.repeat(43),server='https://hub.example.org:8443';
const ctx=vm.createContext({document:{getElementById:get},location:{origin:'https://hub.example.net'},URL,JSON,Math,console,navigator:{},setTimeout(fn){expiry=fn;return 1},clearTimeout(){expiry=null},fetch:async(p,o)=>{request={p,o};return {ok:true,json:async()=>({pairing_code:code,expires_in:600,hub_url:server})}}});
for(const f of ['qrcode.js','common.js'])vm.runInContext(fs.readFileSync(path.join(root,f),'utf8'),ctx);
(async()=>{
 await vm.runInContext('issuePairCode()',ctx);
 assert.equal(request.p,'/api/devices/pair');assert.equal(request.o.method,'POST');
 assert.equal(get('install-qr-block').hidden,false);assert.equal(get('install-pair-code').textContent,code);
 assert(pixels&&pixels.includes(0));assert.equal(pixels[0],255);
 if(process.argv[2])fs.writeFileSync(process.argv[2],Buffer.concat([Buffer.from('P5\n'+width+' '+width+'\n255\n'),Buffer.from(pixels)]));
 expiry();assert.equal(get('install-qr-block').hidden,true);assert.equal(get('install-pair-code').textContent,'');assert.equal(pixels,null);
 console.log('QR generation, canonical address and expiration passed');
})().catch(e=>{console.error(e);process.exitCode=1});
