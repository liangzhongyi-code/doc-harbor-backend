import fs from 'node:fs';
import path from 'node:path';
import assert from 'node:assert/strict';
import {fileURLToPath} from 'node:url';

const root=path.resolve(path.dirname(fileURLToPath(import.meta.url)),'..');
const contract=JSON.parse(fs.readFileSync(path.join(root,'contracts/openapi.yaml'),'utf8'));
const walk=dir=>fs.readdirSync(dir,{withFileTypes:true}).flatMap(e=>e.isDirectory()?walk(path.join(dir,e.name)):[path.join(dir,e.name)]);
const actual=new Set(), declared=new Set(), findings=[];
const normalize=route=>route.replace(/\{[^}]+\}/g,'{id}');
for(const file of walk(path.join(root,'src/main/java')).filter(file=>file.endsWith('Controller.java'))){
 const source=fs.readFileSync(file,'utf8');
 const prefix=source.split('public class')[0].match(/@RequestMapping\("([^"]+)"\)/)?.[1]||'';
 const constants=Object.fromEntries([...source.matchAll(/(?:static\s+final\s+String)\s+(\w+)\s*=\s*"([^"]+)"/g)].map(m=>[m[1],m[2]]));
 for(const match of source.matchAll(/@(Get|Post|Patch|Delete|Put|Request)Mapping(?:\(([^\n]*?)\))?\s+public\s+(?!class\b)/g)){
  const args=match[2]||'';
  let local='';
  const constant=Object.keys(constants).find(name=>new RegExp('^'+name+'(?:\\s*\\+|$)').test(args.trim()));
  if(constant)local=constants[constant]+[...args.matchAll(/"([^"]*)"/g)].map(m=>m[1]).join('');
  else local=args.match(/(?:value\s*=\s*)?"([^"]*)"/)?.[1]||'';
  let routes=[prefix+local];
  const arrayPaths=args.match(/^\s*(?:(?:value|path)\s*=\s*)?\{([^}]+)\}/)?.[1];
  if(arrayPaths)routes=[...arrayPaths.matchAll(/"([^"]*)"/g)].map(value=>prefix+value[1]);
  const choices=routes[0].match(/\{\w+:([^}]+)\}/);
  if(choices)routes=choices[1].split('|').map(value=>routes[0].replace(choices[0],value));
  const methods=match[1]==='Request'?[...args.matchAll(/RequestMethod\.(\w+)/g)].map(m=>m[1].toLowerCase()):[match[1].toLowerCase()];
  for(const route of routes)for(const method of methods)actual.add(method+' '+normalize(route));
 }
}
for(const [route,methods] of Object.entries(contract.paths))for(const [method,op] of Object.entries(methods)){
 if(!['get','post','put','patch','delete','head','options'].includes(method))continue;
 const key=method+' '+normalize(route);declared.add(key);
 if(!actual.has(key))findings.push('契約列出不存在的操作：'+method.toUpperCase()+' '+route);
 if(!op.operationId||!op.responses?.['200'])findings.push('缺少操作或成功 DTO：'+key);
 for(const [,name] of route.matchAll(/\{([^}]+)\}/g))if(!op.parameters?.some(p=>p.in==='path'&&p.name===name&&p.required))findings.push('缺少路徑參數：'+key+' '+name);
 if(['post','patch','delete'].includes(method)&&!route.includes('/integrations/')){
  for(const name of ['Origin','X-CSRF-Token'])if(!op.parameters?.some(p=>p.name===name&&p.required))findings.push('缺少瀏覽器寫入保護標頭：'+key+' '+name);
  if(!['/api/ai-reviews/preview'].includes(route))for(const name of ['X-Client-Id','Idempotency-Key'])if(!op.parameters?.some(p=>p.name===name&&p.required&&p.schema?.format==='uuid'))findings.push('缺少 UUID 請求識別碼：'+key+' '+name);
 }
}
for(const key of actual)if(!declared.has(key))findings.push('實作路由未寫入契約：'+key);
const getSchema=(route,method='get',mime='application/json')=>contract.paths[route]?.[method]?.responses?.['200']?.content?.[mime]?.schema;
const requestSchema=(route,method='post',mime='application/json')=>contract.paths[route]?.[method]?.requestBody?.content?.[mime]?.schema;
function check(name,fn){try{fn()}catch(error){findings.push(name+'：'+error.message)}}
check('Me 不可誤標一般 Entity',()=>assert.equal(getSchema('/api/me').$ref,'#/components/schemas/Me'));
check('內容直接回傳 Analysis',()=>assert.equal(getSchema('/api/versions/{id}/content').$ref,'#/components/schemas/Analysis'));
check('帳密單筆 GET 僅中繼資料',()=>assert.equal(getSchema('/api/credentials/{id}').$ref,'#/components/schemas/Credential'));
check('人員不存在單筆 GET',()=>assert.equal(contract.paths['/api/people/{id}']?.get,undefined));
check('文件匯入必須 multipart',()=>assert.equal(requestSchema('/api/projects/{id}/documents','post','multipart/form-data').$ref,'#/components/schemas/DocumentUpload'));
check('文件原貌是 HTML',()=>assert.equal(getSchema('/api/versions/{id}/preview','get','text/html').type,'string'));
check('新版基底允許 null 但不可省略',()=>{const s=contract.components.schemas.PageInput;assert(s.required.includes('baseLatestVersionId'));assert(s.properties.baseLatestVersionId.anyOf.some(s=>s.type==='null'))});
check('帳密秘密空字串不可轉 null',()=>{for(const key of ['account','password','notes'])assert.equal(contract.components.schemas.CredentialCreate.properties[key].type,'string')});
check('任務操作全面移除',()=>{for(const route of ['/api/tasks','/api/tasks/{id}','/api/tasks/{id}/comments','/api/task-comments/{id}','/api/tasks/{id}/claim','/api/tasks/{id}/transition','/api/reports/preview','/api/reports/{id}/merge','/api/ai-reviews/{id}/adopt'])assert.equal(contract.paths[route],undefined);for(const name of ['Task','TaskComment','TaskSourceReference','TaskClaimInput','TaskTransitionInput','ReportPreview','ReportMergeInput','AIAdoptInput'])assert.equal(contract.components.schemas[name],undefined)});
check('假單建立與取消使用獨立路由',()=>{assert.equal(requestSchema('/api/leaves').$ref,'#/components/schemas/LeaveCreate');assert.equal(requestSchema('/api/leaves/{id}/cancel').$ref,'#/components/schemas/RevisionInput');assert.equal(getSchema('/api/leaves').$ref,'#/components/schemas/LeavePage');for(const field of ['personId','delegatePersonId','allDay','startAt','endAt'])assert(contract.components.schemas.LeaveCreate.required.includes(field));assert.equal(contract.components.schemas.LeaveCreate.properties.reason,undefined)});
check('日報日期分頁與日報明細為不同封套',()=>{assert.equal(getSchema('/api/reports/days').$ref,'#/components/schemas/ReportDayPage');assert.equal(getSchema('/api/reports').$ref,'#/components/schemas/ReportPage');const day=contract.components.schemas.ReportDay;assert.deepEqual(day.required,['date','reportCount']);assert.equal(day.properties.id,undefined);assert.equal(day.properties.reportCount.minimum,1);assert.equal(contract.paths['/api/reports/days'].post,undefined);const params=contract.paths['/api/reports/days'].get.parameters;for(const name of ['projectId','search','personId','date','page','pageSize'])assert(params.some(p=>p.name===name));assert.equal(params.find(p=>p.name==='pageSize').schema.default,25)});
check('AI 預覽警告為字串',()=>assert.equal(contract.components.schemas.AIReviewPreview.properties.warnings.items.type,'string'));
check('Signal 同步必須專用認證',()=>assert.deepEqual(contract.paths['/api/integrations/signal-harbor/incidents'].post.security,[{SignalBearer:[]}]));
check('富文字 content 是直接 doc',()=>assert.equal(contract.components.schemas.PageInput.properties.content.$ref,'#/components/schemas/RichDocument'));
const ids=new Set();
for(const methods of Object.values(contract.paths))for(const op of Object.values(methods)){if(ids.has(op.operationId))findings.push('重複 operationId：'+op.operationId);ids.add(op.operationId)}
function refs(value){if(!value||typeof value!=='object')return;if(value.$ref?.startsWith('#/')){let resolved=contract;for(const part of value.$ref.slice(2).split('/'))resolved=resolved?.[part];if(!resolved)findings.push('無效參照：'+value.$ref)}Object.values(value).forEach(refs)}refs(contract);
if(findings.length){console.error(findings.join('\n'));process.exitCode=1}else console.log(`契約與 Java 實作路由完全一致：${actual.size} 個操作；關鍵 DTO、multipart、保護標頭及參照檢查通過。此檢查不取代真實 API 整合驗證。`);
