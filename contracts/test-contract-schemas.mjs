import fs from 'node:fs';
import assert from 'node:assert/strict';
import Ajv2020 from 'ajv/dist/2020.js';

const contract=JSON.parse(fs.readFileSync(new URL('./openapi.yaml',import.meta.url),'utf8'));
const ajv=new Ajv2020({strict:false,allErrors:true,validateFormats:false});
ajv.addSchema({$id:'urn:doc-harbor:contract',...contract});
const validators=new Map();
for(const name of Object.keys(contract.components.schemas))validators.set(name,ajv.compile({$ref:'urn:doc-harbor:contract#/components/schemas/'+name}));
let cases=0;
function valid(name,value){const validate=validators.get(name);assert(validate(value),name+' 應接受此 DTO：'+JSON.stringify(validate.errors));cases++}
function invalid(name,value){assert.equal(validators.get(name)(value),false,name+' 應拒絕此 DTO');cases++}
const base={id:'11111111-1111-4111-8111-111111111111',kind:'credential',revision:1,state:'active',ownerProjectId:'project-id',parentId:'project-id',createdAt:'2026-12-01T00:00:00Z',updatedAt:'2026-12-01T00:00:00Z'};
const document={type:'doc',content:[{type:'paragraph',attrs:{textAlign:null},content:[{type:'text',text:'文件',marks:[{type:'textStyle',attrs:{color:'#5c8df6'}}]}]},{type:'image',attrs:{src:'attachment:image-id',attachmentId:'image-id',alt:null,title:null}}]};
valid('RichDocument',document);
valid('PageInput',{title:'文件',content:document,sourceSchemaVersion:1,baseLatestVersionId:null,sourceAttachmentMap:{'image-id':'image-id'}});
invalid('PageInput',{title:'文件',content:document});
invalid('PageInput',{title:'文件',content:{schemaVersion:1,document},baseLatestVersionId:null});
invalid('RichDocument',{type:'doc',content:[{type:'script',text:'alert(1)'}]});
invalid('RichImage',{type:'image',attrs:{src:'https://external.test/a.png',attachmentId:'image-id'}});
invalid('RichImage',{type:'image',attrs:{src:'attachment:image-id',attachmentId:'image-id',width:null}});
invalid('RichTextMark',{type:'textStyle',attrs:{color:'#5c8df6',fontFamily:null}});
invalid('RichTextMark',{type:'link',attrs:{href:'javascript:alert(1)'}});
valid('CredentialCreate',{projectId:'project-id',name:'測試帳號',role:'系統管理員',account:'',password:'',notes:''});
invalid('CredentialCreate',{projectId:'project-id',name:'測試帳號',password:null});
valid('Credential',{...base,projectId:'project-id',name:'測試帳號',active:true});
invalid('Credential',{...base,projectId:'project-id',name:'測試帳號',active:true,password:'不得出現在列表'});
valid('WorkspaceResult',{configured:false});
invalid('WorkspaceResult',{configured:true});
const workspaceEntry={id:'60112233-4455-4677-8899-aabbccddeeff',label:'共用',url:'https://api.example.test/#/project/common',enabled:true};
valid('WorkspaceInput',{url:workspaceEntry.url,label:'單入口'});
valid('WorkspaceInput',{entries:[workspaceEntry],defaultEntryId:workspaceEntry.id.toUpperCase(),revision:2});
valid('WorkspaceEntryInput',{id:workspaceEntry.id.toUpperCase(),label:'後台',url:workspaceEntry.url});
valid('WorkspaceResult',{...base,kind:'api-workspace',configured:true,url:workspaceEntry.url,label:workspaceEntry.label,entries:[workspaceEntry],defaultEntryId:workspaceEntry.id});
invalid('WorkspaceInput',{});
invalid('WorkspaceInput',{entries:[]});
invalid('WorkspaceInput',{entries:Array.from({length:33},()=>workspaceEntry)});
invalid('WorkspaceInput',{entries:[{...workspaceEntry,id:'admin'}]});
invalid('WorkspaceInput',{entries:[{...workspaceEntry,enabled:'false'}]});
invalid('WorkspaceInput',{entries:[{...workspaceEntry,label:'x'.repeat(121)}]});
invalid('WorkspaceInput',{entries:[workspaceEntry],defaultEntryId:'1-1-1-1-1'});
invalid('WorkspaceResult',{...base,kind:'api-workspace',configured:true,url:workspaceEntry.url,label:workspaceEntry.label,entries:[{...workspaceEntry,id:workspaceEntry.id.toUpperCase()}],defaultEntryId:workspaceEntry.id});
valid('PublishInput',{expectedLatestVersionId:null,confirmWarnings:true});
invalid('PublishInput',{confirmWarnings:true});
valid('ReportDay',{date:'2026-12-03',reportCount:26});
invalid('ReportDay',{date:'2026-12-03',reportCount:0});
invalid('ReportDay',{date:'2026-12-03',reportCount:1.5});
invalid('ReportDay',{date:'2026-12-03',reportCount:2,id:'not-a-report'});
invalid('ReportDay',{reportCount:2});
valid('ReportDayPage',{items:[{date:'2026-12-03',reportCount:26}],total:1,page:1,pageSize:25});
valid('ReportDayPage',{items:[],total:0,page:1,pageSize:25});
invalid('ReportDayPage',{items:[{date:'2026-12-03',reportCount:0}],total:1,page:1,pageSize:25});
valid('ReportCreate',{personId:'person-id',date:'2026-12-03',completed:'手動日報',projectIds:[],actorPersonId:''});
valid('ReportCreate',{personId:'person-id',date:'2026-12-03',actorPersonId:null});
invalid('ReportCreate',{personId:'person-id',date:'2026-12-03',actorPersonId:'person'});
invalid('ReportCreate',{personId:'person-id',date:'2026-12-03',taskIds:[]});
invalid('ReportPatch',{revision:1,mergedEventIds:[]});
invalid('IssueCreate',{title:'本站問題',taskId:null});
invalid('IssuePatch',{revision:1,taskId:'removed-task'});
invalid('ReportCreate',{personId:'person-id',date:'2026-12-03',taskId:null});
invalid('EnvironmentCreate',{projectId:'project-id',name:'DEV',taskIds:[]});
valid('IssueCreate',{title:'本站問題',description:'手動回報'});
valid('History',{items:[]});
valid('IncidentInput',{sourceInstanceId:'da8d5f33-1b63-4f72-a397-fbf7693ac138',incidentId:'e17017c4-56f3-47b3-a8f3-5e4fe35ba927',sourceRevision:1,target:'test',monitorState:'open',summary:'服務無回應'});
invalid('IncidentInput',{sourceInstanceId:'da8d5f33-1b63-4f72-a397-fbf7693ac138',incidentId:'e17017c4-56f3-47b3-a8f3-5e4fe35ba927',sourceRevision:1,target:'test',monitorState:'open',summary:'服務無回應',command:'curl external'});
const uuidIncident={sourceInstanceId:'da8d5f33-1b63-4f72-a397-fbf7693ac138',incidentId:'e17017c4-56f3-47b3-a8f3-5e4fe35ba927',sourceRevision:1,target:'test',monitorState:'open',summary:'UUID 事件'};
valid('IncidentInput',{...uuidIncident,sourceInstanceId:uuidIncident.sourceInstanceId.toUpperCase(),incidentId:uuidIncident.incidentId.toUpperCase()});
invalid('IncidentInput',{...uuidIncident,sourceInstanceId:'monitor'});
invalid('IncidentInput',{...uuidIncident,incidentId:'1-1-1-1-1'});
invalid('IncidentInput',{...uuidIncident,incidentId:uuidIncident.incidentId.replaceAll('-','')});
const createProjectOperation=contract.paths['/api/projects'].post;
for(const name of ['X-Client-Id','Idempotency-Key']){
 const shape=createProjectOperation.parameters.find(parameter=>parameter.name===name).schema;
 const check=ajv.compile(shape);
 assert(check('DA8D5F33-1B63-4F72-A397-FBF7693AC138'));cases++;
 assert.equal(check('1-1-1-1-1'),false);cases++;
}
const actorShape=createProjectOperation.parameters.find(parameter=>parameter.name==='X-Actor-Person-Id').schema;
const checkActor=ajv.compile(actorShape);
for(const actor of ['', '  ', 'DA8D5F33-1B63-4F72-A397-FBF7693AC138']){assert(checkActor(actor));cases++;}
assert.equal(checkActor('person'),false);cases++;


invalid('ConfirmedRevisionInput',{revision:1,confirm:false});

const issueImage={...base,kind:'attachment',ownerProjectId:null,parentId:'issue-id',projectId:null,ownerKind:'issue',ownerId:'issue-id',token:'image-id',mime:'image/png',filename:'screen.png',width:800,height:600,bytes:1000,hash:'abc',purpose:'screenshot'};
valid('Attachment',issueImage);
valid('IssueAttachmentUpload',{file:'binary-image'});
invalid('IssueAttachmentUpload',{});
invalid('IssueAttachmentUpload',{file:'image',purpose:'richtext'});
invalid('Attachment',{...issueImage,ownerKind:'project'});
assert(contract.paths['/api/issues/{id}/attachments'].post.requestBody.content['multipart/form-data']);

valid('CurrentContacts',{at:'2026-12-01T00:00:00Z',items:[{sourceKind:'duty',id:'d1',projectId:null,scope:'API',personId:'p1',contactPersonId:null,dutyId:'d1',delegationId:'x1',needsReassignment:true}]});
invalid('CurrentContacts',{at:'2026-12-01T00:00:00Z',items:[{scope:'API',personId:'p1'}]});
valid('Liveness',{live:true});
invalid('Liveness',{ready:true});
const backup={schemaVersion:2,backupKind:'docharbor-project-documents',exportedAt:'2026-12-02T00:00:00Z',project:{id:'p',name:'專案'},requirements:[],documents:[],versions:[],comments:[],links:[],attachments:[],originals:[],attachmentFiles:[],excludedKinds:['credential','task','trash'],manifestHash:'0'.repeat(64)};
valid('ProjectBackupV2',backup);valid('BackupImportInput',{manifest:backup});
invalid('BackupImportInput',{manifest:{...backup,schemaVersion:3}});
const incompleteBackup={...backup};delete incompleteBackup.attachmentFiles;invalid('ProjectBackupV2',incompleteBackup);
valid('BackupConfig',{maxBytes:67108864,maxOriginalBytes:41943040,maxEntries:10000,excludedKinds:['credential']});
invalid('BackupConfig',{maxBytes:0,maxOriginalBytes:1,maxEntries:10000,excludedKinds:[]});
valid('Comment',{...base,kind:'comment',versionId:'old-version',body:'歷史留言',quote:'a'.repeat(8000),replyTo:null,resolved:false,decision:false,authorName:'來源作者',actorVerified:false});
invalid('CommentCreate',{body:'新留言',quote:'a'.repeat(4001)});
valid('BackupLink',{id:'old-link',name:'來源連結',url:'https://example.invalid',projectId:'p',requirementId:null,sort:1e-7});
valid('Link',{...base,kind:'link',name:'來源連結',description:'',url:'https://example.invalid',projectId:'p',requirementId:null,sort:1e-7});
valid('Version',{...base,kind:'version',documentId:'old-document',status:'failed',sourceFormat:'html',sourceSchemaVersion:0,baseLatestVersionId:null,originalFilename:'old.html',hash:'0'.repeat(64),bytes:100});
const leaveInput={personId:'11111111-1111-4111-8111-111111111111',delegatePersonId:'22222222-2222-4222-8222-222222222222',allDay:false,startAt:'2026-11-20T09:00:00Z',endAt:'2026-11-20T10:00:00Z'};
valid('LeaveCreate',leaveInput);valid('LeavePatch',{...leaveInput,revision:2});
invalid('LeaveCreate',{...leaveInput,allDay:'true'});invalid('LeaveCreate',{...leaveInput,personId:'person-alias'});invalid('LeaveCreate',{...leaveInput,reason:'不收集原因'});invalid('LeavePatch',leaveInput);
const leaveSnapshot={leaveId:'33333333-3333-4333-8333-333333333333',revision:1,personName:'桐谷',delegateName:'和人',allDay:false,startAt:leaveInput.startAt,endAt:leaveInput.endAt,status:'submitted'};
const leaveEvent={schemaVersion:1,sourceInstanceId:'44444444-4444-4444-8444-444444444444',eventId:'55555555-5555-4555-8555-555555555555',eventType:'leave.created',occurredAt:'2026-11-19T00:00:00Z',leave:leaveSnapshot};
valid('LeaveNotificationEvent',leaveEvent);invalid('LeaveNotificationEvent',{...leaveEvent,roomId:'!not-allowed:example.invalid'});
const daily={schemaVersion:1,sourceInstanceId:leaveEvent.sourceInstanceId,eventId:leaveEvent.eventId,eventType:'leave.daily',occurredAt:leaveEvent.occurredAt,date:'2026-11-20',entries:[leaveSnapshot],part:1,parts:1};valid('LeaveNotificationEvent',daily);invalid('LeaveNotificationEvent',{...daily,entries:Array.from({length:21},()=>leaveSnapshot)});invalid('LeaveNotificationEvent',{...daily,part:0});
valid('LeaveNotificationReceipt',{accepted:true,eventId:leaveEvent.eventId});invalid('LeaveNotificationReceipt',{accepted:false,eventId:leaveEvent.eventId});
const live=process.argv.indexOf('--live');
const manualNode={id:'11111111-1111-4111-8111-111111111111',type:'manual',title:'開發手冊',parentId:null,sortOrder:0};
valid('ManualLibrary',{revision:0,nodes:[],documents:[]});
valid('ManualLibraryInput',{revision:0,nodes:[manualNode]});
valid('ManualNode',{...manualNode,type:'document',parentId:'22222222-2222-4222-8222-222222222222',documentId:'33333333-3333-4333-8333-333333333333',available:false});
invalid('ManualLibraryInput',{revision:-1,nodes:[]});
invalid('ManualLibraryInput',{revision:1,nodes:[{...manualNode,id:'not-uuid'}]});
invalid('ManualLibraryInput',{revision:1,nodes:[{...manualNode,type:'task'}]});
invalid('ManualLibraryInput',{revision:1,nodes:[{...manualNode,sortOrder:-1}]});
invalid('ManualLibraryInput',{revision:1,nodes:[{...manualNode,title:''}]});
if(live>=0){
 const origin=process.argv[live+1];assert(origin&&/^https?:\/\/(localhost|127\.0\.0\.1)(:\d+)?$/.test(origin),'live 驗證僅接受明確本機 origin');
 for(const [route,name] of [['/health','Health'],['/api/health/live','Liveness'],['/api/health/ready','Health'],['/api/backup-config','BackupConfig'],['/api/me','Me'],['/api/projects?pageSize=25','ProjectPage'],['/api/people?pageSize=25','PersonPage'],['/api/reports?pageSize=25','ReportPage'],['/api/credentials?pageSize=25','CredentialPage']]){
  const response=await fetch(origin+route);assert(response.ok,route+' 未成功：'+response.status);valid(name,await response.json());
 }
}
console.log(`${validators.size} 個 JSON Schema 編譯通過；${cases} 個正反 DTO 案例通過。格式與跨欄位業務限制仍由 Java 整合測試驗證。`);
