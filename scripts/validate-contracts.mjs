import fs from 'node:fs';
import path from 'node:path';
import {fileURLToPath} from 'node:url';

const root=path.resolve(path.dirname(fileURLToPath(import.meta.url)),'..');
const contract=JSON.parse(fs.readFileSync(path.join(root,'contracts/openapi.yaml'),'utf8'));
const errors=[];
const operationIds=new Set();
let operations=0;
for(const [route,methods] of Object.entries(contract.paths)) {
  if(!route.startsWith('/api/')&&route!=='/health')errors.push(`API path 必須以 /api/ 開始：${route}`);
  for(const [method,operation] of Object.entries(methods)) {
    if(!['get','post','put','patch','delete','head','options'].includes(method))continue;
    operations++;
    if(!operation.operationId||operationIds.has(operation.operationId))errors.push(`operationId 缺失或重複：${route} ${method}`);
    operationIds.add(operation.operationId);
    for(const name of [...route.matchAll(/\{([^}]+)\}/g)].map(match=>match[1])) {
      if(!operation.parameters?.some(parameter=>parameter.in==='path'&&parameter.name===name&&parameter.required))errors.push(`缺少 path parameter：${route} ${name}`);
    }
    if(!operation.responses||!Object.keys(operation.responses).some(code=>code.startsWith('2')))errors.push(`缺少成功回應：${route}`);
  }
}
function references(value) {
  if(!value||typeof value!=='object')return;
  if(value.$ref?.startsWith('#/')) {
    let target=contract;
    for(const segment of value.$ref.slice(2).split('/'))target=target?.[segment];
    if(!target)errors.push(`無效 schema reference：${value.$ref}`);
  }
  Object.values(value).forEach(references);
}
references(contract);
for(const route of Object.keys(contract.paths))if(/^\/api\/(?:tasks(?:\/|$)|task-comments(?:\/|$))/.test(route)||route==='/api/reports/preview'||route==='/api/reports/{id}/merge'||route==='/api/ai-reviews/{id}/adopt')errors.push(`退役任務操作仍出現在契約：${route}`);

if(process.argv.includes('documentation')||process.argv.includes('--documentation')) {
  const walk=directory=>fs.readdirSync(directory,{withFileTypes:true}).flatMap(entry=>entry.isDirectory()?walk(path.join(directory,entry.name)):path.extname(entry.name)==='.md'?[path.join(directory,entry.name)]:[]);
  for(const file of walk(path.join(root,'openspec'))) {
    const source=fs.readFileSync(file,'utf8');
    for(const [,href] of source.matchAll(/\[[^\]]*\]\(([^)]+)\)/g)) {
      if(/^(?:https?:|#|mailto:|[A-Z]:)/i.test(href))continue;
      const target=path.resolve(path.dirname(file),decodeURIComponent(href.split('#')[0]));
      if(!fs.existsSync(target))errors.push(`文件連結不存在：${path.relative(root,file)} → ${href}`);
    }
  }
}
if(errors.length){process.stderr.write(errors.join('\n')+'\n');process.exitCode=1;}
else process.stdout.write(`契約結構檢查通過：${Object.keys(contract.paths).length} 個路徑、${operations} 個操作。此結果不取代 API／UI 整合驗證。\n`);
